package com.bms.processing.service.task;

import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseStatusEventEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseStatusEventRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.repository.SlaPolicyRepository;
import com.bms.processing.repository.VendorStatusEventRepository;
import com.bms.processing.service.CaseStatusEventListener;
import com.bms.processing.service.task.TaskService.TaskFilter;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.ScratchPostgres;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.EnumSet;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage C on real PostgreSQL, on a schema built only by the migrations. */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@DataJpaTest(properties = {"spring.jpa.hibernate.ddl-auto=validate", "spring.jpa.show-sql=false"})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({CaseStatusEventListener.class, WorkManagementPostgresTest.Config.class})
class WorkManagementPostgresTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    private static String database;

    @DynamicPropertySource
    static void migratedDatabase(DynamicPropertyRegistry registry) throws Exception {
        database = ScratchPostgres.createMigrated("prism_wm_");

        registry.add("spring.datasource.url", () -> ScratchPostgres.url(database));
        registry.add("spring.datasource.username", () -> ScratchPostgres.USER);
        registry.add("spring.datasource.password", () -> ScratchPostgres.PASSWORD);
    }

    @AfterAll
    static void drop() {
        ScratchPostgres.drop(database);
    }

    @Autowired CaseRecordRepository cases;
    @Autowired CaseStatusEventRepository statusEvents;
    @Autowired VendorStatusEventRepository vendorEvents;
    @Autowired CaseTaskRepository tasks;
    @Autowired CaseAssignmentRepository assignments;
    @Autowired SlaPolicyRepository policies;
    @Autowired JdbcTemplate jdbc;

    private static final Instant NOW = Instant.parse("2026-10-01T12:00:00Z");

    @Test
    @WithMockUser(username = "nurse")
    void statusAndVendorChangesAreRecordedOnPostgreSql() {
        CaseRecordEntity c = SyntheticData.adultCase("PG1");
        c.setPatientStatus(PatientStatus.UPCOMING);
        c = cases.save(c);

        c.setPatientStatus(PatientStatus.ACQUIRED);
        c.setImekaStatus(ThirdPartyStatus.SENT);
        c = cases.save(c);

        List<CaseStatusEventEntity> list = statusEvents.findByCaseRecordIdOrderByOccurredAtAsc(c.getId());
        assertEquals(2, list.size());
        assertEquals(PatientStatus.UPCOMING, list.get(1).getFromStatus());
        assertEquals(PatientStatus.ACQUIRED, list.get(1).getToStatus());
        assertEquals(NOW, list.get(1).getOccurredAt());
        assertEquals("nurse", list.get(1).getActor());
        assertEquals(1, vendorEvents.findByCaseRecordIdIn(List.of(c.getId())).size());
    }

    @Test
    void everyTaskQueryRunsOnPostgreSql() {
        CaseRecordEntity c = cases.save(SyntheticData.adultCase("PG2"));

        CaseTaskEntity t = new CaseTaskEntity();
        t.setTitle("synthetic");
        t.setCreatedByName("tester");
        t.setCreatedAt(NOW);
        t.setUpdatedAt(NOW);
        t.setCaseRecordId(c.getId());
        t.setSiteName("Test Site");
        t.setAssigneeUserId("someone");
        t.setDueAt(NOW.minusSeconds(60));
        t.setPriority(TaskPriority.HIGH);
        tasks.save(t);

        var all = new TaskFilter("someone", false, "test site", TaskPriority.HIGH, EnumSet.of(TaskStatus.OPEN), NOW.minusSeconds(3600), NOW, true, c.getId(), "SYN");
        assertEquals(1, tasks.findAll(TaskService.specification(all, NOW)).size());
        assertEquals(1, tasks.findAll(TaskService.specification(TaskFilter.active(), NOW)).size());
        assertEquals(0, tasks.findAll(TaskService.specification(new TaskFilter(null, true, null, null, null, null, null, false, null, null), NOW)).size());

        tasks.findByCaseRecordIdOrderByCreatedAtDesc(c.getId());
        tasks.findByRelatedIssueIdOrderByCreatedAtDesc(1L);
        tasks.findByAssigneeUserIdAndStatusInOrderByDueAtAsc("someone", EnumSet.of(TaskStatus.OPEN));
        tasks.findByStatusInAndDueAtBefore(EnumSet.of(TaskStatus.OPEN), NOW);
        tasks.findByStatusInAndDueAtBetween(EnumSet.of(TaskStatus.OPEN), NOW, NOW.plusSeconds(60));
        tasks.countByAssigneeUserIdAndStatusIn("someone", EnumSet.of(TaskStatus.OPEN));
    }

    @Test
    void deletingACaseCascadesToItsTasksOwnershipAndHistoryInTheDatabase() {
        CaseRecordEntity c = cases.save(SyntheticData.adultCase("PG3"));
        Long id = c.getId();

        CaseAssignmentEntity a = new CaseAssignmentEntity();
        a.setCaseRecordId(id);
        a.setOwnerUserId("u");
        a.setOwnerName("U");
        a.setAssignedAt(NOW);
        a.setAssignedBy("t");
        assignments.save(a);

        CaseTaskEntity t = new CaseTaskEntity();
        t.setTitle("x");
        t.setCreatedByName("t");
        t.setCreatedAt(NOW);
        t.setUpdatedAt(NOW);
        t.setCaseRecordId(id);
        tasks.save(t);
        jdbc.update("insert into case_task_event (task_id, event_type, actor, created_at) values (?, 'CREATED', 't', now())", t.getId());

        assertTrue(statusEvents.findByCaseRecordIdIn(List.of(id)).size() >= 1);

        cases.deleteById(id);

        assertEquals(0, assignments.findByCaseRecordIdIn(List.of(id)).size());
        assertEquals(0, tasks.findByCaseRecordIdOrderByCreatedAtDesc(id).size());
        assertEquals(0, jdbc.queryForObject("select count(*) from case_task_event where task_id = ?", Integer.class, t.getId()));
        assertEquals(0, statusEvents.findByCaseRecordIdIn(List.of(id)).size());
    }

    @Test
    void theDatabaseRefusesTwoEnabledPoliciesForTheSameScopeButAllowsADisabledOne() {
        policies.deleteAll();

        SlaPolicyEntity first = policy("first", true);
        policies.saveAndFlush(first);

        assertThrows(Exception.class, () -> policies.saveAndFlush(policy("second", true)));

        policies.saveAndFlush(policy("disabled twin", false));
        assertEquals(2, policies.count());
    }

    private static SlaPolicyEntity policy(String name, boolean enabled) {
        SlaPolicyEntity p = new SlaPolicyEntity();
        p.setName(name);
        p.setStage(SlaStage.PROCESSING);
        p.setTargetMinutes(60);
        p.setClockMode(ClockMode.CALENDAR);
        p.setEnabled(enabled);
        return p;
    }
}
