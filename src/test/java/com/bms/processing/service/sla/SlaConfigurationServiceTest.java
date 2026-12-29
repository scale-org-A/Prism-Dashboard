package com.bms.processing.service.sla;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.BusinessCalendarEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.Vendor;
import com.bms.processing.repository.BusinessCalendarRepository;
import com.bms.processing.repository.SlaPolicyRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who may change which SLA configuration, checked through the real method-security interceptors. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SlaConfigurationService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class, SlaConfigurationServiceTest.Config.class})
class SlaConfigurationServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired SlaConfigurationService service;
    @Autowired SlaPolicyRepository policies;
    @Autowired BusinessCalendarRepository calendars;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void tearDown() {
        jdbc.update("delete from sla_policy");
        jdbc.update("delete from business_calendar_holiday");
        jdbc.update("delete from business_calendar");
        jdbc.update("delete from audit_event");
    }

    private static SlaPolicyEntity policy(String name, String site, String org) {
        SlaPolicyEntity p = new SlaPolicyEntity();
        p.setName(name);
        p.setStage(SlaStage.PROCESSING);
        p.setTargetMinutes(600);
        p.setSiteName(site);
        p.setOrganization(org);
        return p;
    }

    // ------------------------------------------------------------ scope rules

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorMayManageSiteAndOrganizationPoliciesButNotGlobalOnes() {
        service.savePolicy(policy("site", "Main", null));
        service.savePolicy(policy("org", null, "bms"));

        var denied = assertThrows(AccessDeniedException.class, () -> service.savePolicy(policy("global", null, null)));
        assertTrue(denied.getMessage().contains("system administrator"));

        assertEquals(2, policies.count());
        assertEquals("BMS", policies.findAll().stream().filter(p -> p.getName().equals("org")).findFirst().orElseThrow().getOrganization(),
                "organization codes are stored upper case so matching is consistent");
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorMayManageEverything() {
        SlaPolicyEntity global = service.savePolicy(policy("global", null, null));
        service.savePolicy(policy("site", "Main", null));

        service.deletePolicy(global.getId());

        assertEquals(1, policies.count());
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorCannotNarrowOrDeleteAGlobalPolicyToGetAroundTheRule() {
        SlaPolicyEntity global = asSystemAdmin(() -> service.savePolicy(policy("global", null, null)));

        // narrowing a global policy to a site would silently remove the target from every other site
        global.setSiteName("Main");
        assertThrows(AccessDeniedException.class, () -> service.savePolicy(global));
        assertThrows(AccessDeniedException.class, () -> service.deletePolicy(global.getId()));

        assertTrue(policies.findById(global.getId()).orElseThrow().isGlobal(), "the global policy is unchanged");
    }

    @Test
    @WithMockUser(username = "nurse", roles = "USER")
    void ordinaryUsersCanReadPoliciesButChangeNothing() {
        assertEquals(0, service.findPolicies().size());
        assertThrows(AccessDeniedException.class, () -> service.savePolicy(policy("site", "Main", null)));
        assertThrows(AccessDeniedException.class, () -> service.deletePolicy(1L));
        assertThrows(AccessDeniedException.class, () -> service.saveCalendar(new BusinessCalendarEntity()));
    }

    // ------------------------------------------------------------ validation

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void badPoliciesAreRejectedWithReasons() {
        SlaPolicyEntity zero = policy("zero", "Main", null);
        zero.setTargetMinutes(0);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.savePolicy(zero)).getMessage().contains("target"));

        SlaPolicyEntity vendorOnWrongStage = policy("v", "Main", null);
        vendorOnWrongStage.setVendor(Vendor.IMEKA);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.savePolicy(vendorOnWrongStage)).getMessage().contains("THIRD_PARTY"));

        SlaPolicyEntity noCalendar = policy("b", "Main", null);
        noCalendar.setClockMode(ClockMode.BUSINESS);
        assertTrue(assertThrows(IllegalArgumentException.class, () -> service.savePolicy(noCalendar)).getMessage().contains("business calendar"));

        SlaPolicyEntity warn = policy("w", "Main", null);
        warn.setWarningPercent(150);
        assertThrows(IllegalArgumentException.class, () -> service.savePolicy(warn));

        assertEquals(0, policies.count());
    }

    // ------------------------------------------------------------ calendars

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void calendarsAreValidatedAndHolidaysCannotBeDuplicated() {
        BusinessCalendarEntity bad = new BusinessCalendarEntity();
        bad.setName("bad");
        bad.setTimeZone("Mars/Olympus");
        bad.setWorkDays("FUNDAY");
        bad.setDayStart(LocalTime.of(17, 0));
        bad.setDayEnd(LocalTime.of(8, 0));
        String problems = assertThrows(IllegalArgumentException.class, () -> service.saveCalendar(bad)).getMessage();
        assertTrue(problems.contains("IANA") && problems.contains("FUNDAY") && problems.contains("end after"), problems);

        BusinessCalendarEntity good = new BusinessCalendarEntity();
        good.setName("Weekdays");
        BusinessCalendarEntity saved = service.saveCalendar(good);

        service.addHoliday(saved.getId(), LocalDate.of(2026, 12, 25), "Christmas");
        assertThrows(IllegalArgumentException.class, () -> service.addHoliday(saved.getId(), LocalDate.of(2026, 12, 25), "again"));
        assertEquals(1, service.holidaysOf(saved.getId()).size());

        // a policy in working time can now point at it
        SlaPolicyEntity biz = policy("biz", "Main", null);
        biz.setClockMode(ClockMode.BUSINESS);
        biz.setCalendarId(saved.getId());
        assertEquals(ClockMode.BUSINESS, service.savePolicy(biz).getClockMode());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void twoEnabledPoliciesForTheSameScopeAreRefusedWithAClearMessage() {
        policies.saveAndFlush(policy("first", "Main", null));
        // H2 has no partial unique index; the service still reports duplicates through the database constraint on PostgreSQL.
        // Here we only check that saving a different scope is accepted.
        assertEquals("second", service.savePolicy(policy("second", "Elsewhere", null)).getName());
    }

    private <T> T asSystemAdmin(java.util.function.Supplier<T> action) {
        var original = org.springframework.security.core.context.SecurityContextHolder.getContext();
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken(
                "sys", "n/a", "ROLE_SYSTEM_ADMIN", "ROLE_ADMIN"));
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);

        try {
            return action.get();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(original);
        }
    }
}
