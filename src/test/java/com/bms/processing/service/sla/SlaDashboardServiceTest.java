package com.bms.processing.service.sla;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.BusinessCalendarEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
import com.bms.processing.repository.BusinessCalendarRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.SlaPolicyRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.sla.SlaDashboardService.Dashboard;
import com.bms.processing.service.sla.SlaDashboardService.DashboardFilter;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.sql.Timestamp;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The dashboard over synthetic cases whose histories are inserted directly, as the history listener would have. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({SlaDashboardService.class, CaseHistoryAssembler.class, CaseRecordService.class, CaseIssueService.class,
        AuditEventService.class, CurrentUserService.class, AccessPolicy.class, SlaDashboardServiceTest.Config.class})
@WithMockUser(username = "nurse", roles = "USER")
class SlaDashboardServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-14T20:00:00Z"));
        }
    }

    private static final Instant NOW = Instant.parse("2026-10-14T20:00:00Z"); // Wed 15:00 in Chicago

    @Autowired SlaDashboardService dashboard;
    @Autowired CaseRecordRepository cases;
    @Autowired SlaPolicyRepository policies;
    @Autowired BusinessCalendarRepository calendars;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;

    @MockitoBean NotificationService notificationService;

    @BeforeEach
    void setUp() {
        clock.set(NOW);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from vendor_status_event");
        jdbc.update("delete from case_status_event");
        jdbc.update("delete from sla_policy");
        jdbc.update("delete from business_calendar");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
    }

    // ------------------------------------------------------------ fixtures

    private CaseRecordEntity caseAt(String suffix, PatientStatus status, String site) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);
        c.setPatientStatus(status);
        c.setSiteName(site);
        return cases.save(c);
    }

    private void transition(CaseRecordEntity c, PatientStatus from, PatientStatus to, Instant at) {
        jdbc.update("insert into case_status_event (case_record_id, from_status, to_status, occurred_at, actor) values (?, ?, ?, ?, 'test')",
                c.getId(), from == null ? null : from.name(), to.name(), Timestamp.from(at));
    }

    private void vendor(CaseRecordEntity c, Vendor v, ThirdPartyStatus to, Instant at) {
        jdbc.update("insert into vendor_status_event (case_record_id, vendor, from_status, to_status, occurred_at, actor) values (?, ?, null, ?, ?, 'test')",
                c.getId(), v.name(), to.name(), Timestamp.from(at));
    }

    private SlaPolicyEntity policy(SlaStage stage, int hours, ClockMode mode, Long calendarId) {
        SlaPolicyEntity p = new SlaPolicyEntity();
        p.setName(stage + " " + hours + "h");
        p.setStage(stage);
        p.setTargetMinutes(hours * 60);
        p.setClockMode(mode);
        p.setCalendarId(calendarId);
        return policies.save(p);
    }

    private static Instant ago(int hours) {
        return NOW.minus(Duration.ofHours(hours));
    }

    // ------------------------------------------------------------ open cases

    @Test
    void openCasesAreSortedIntoOverdueApproachingAndOkAgainstTheirPolicy() {
        policy(SlaStage.PROCESSING, 10, ClockMode.CALENDAR, null);

        CaseRecordEntity late = caseAt("LATE", PatientStatus.PROCESSING, "Main");
        transition(late, null, PatientStatus.UPCOMING, ago(40));
        transition(late, PatientStatus.UPCOMING, PatientStatus.PROCESSING, ago(12));
        CaseRecordEntity near = caseAt("NEAR", PatientStatus.PROCESSING, "Main");
        transition(near, null, PatientStatus.UPCOMING, ago(40));
        transition(near, PatientStatus.UPCOMING, PatientStatus.PROCESSING, ago(9));
        CaseRecordEntity fine = caseAt("FINE", PatientStatus.PROCESSING, "Main");
        transition(fine, null, PatientStatus.UPCOMING, ago(40));
        transition(fine, PatientStatus.UPCOMING, PatientStatus.PROCESSING, ago(1));

        Dashboard d = dashboard.build(DashboardFilter.all());

        assertEquals(List.of(late.getId()), d.overdue().stream().map(i -> i.record().getId()).toList());
        assertEquals(List.of(near.getId()), d.approaching().stream().map(i -> i.record().getId()).toList());
        assertEquals(SlaStage.PROCESSING, d.overdue().get(0).stage());
        assertEquals(3, d.casesConsidered());
    }

    @Test
    void anOpenCaseWithNoRecordedEntryTimeIsNeverCalledOverdue() {
        policy(SlaStage.PROCESSING, 1, ClockMode.CALENDAR, null);
        caseAt("OLD", PatientStatus.PROCESSING, "Main"); // no history at all

        Dashboard d = dashboard.build(DashboardFilter.all());

        assertTrue(d.overdue().isEmpty());
        assertEquals(1, d.inFlightWithoutDeadline());
    }

    @Test
    void casesWithNoPolicyAreNotJudgedAndHeldCasesArePausedNotOverdue() {
        CaseRecordEntity c = caseAt("NOPOL", PatientStatus.PROCESSING, "Main");
        transition(c, PatientStatus.UPCOMING, PatientStatus.PROCESSING, ago(500));
        policy(SlaStage.PROCESSING, 1, ClockMode.CALENDAR, null);
        CaseRecordEntity held = caseAt("HELD", PatientStatus.ON_HOLD, "Main");
        transition(held, PatientStatus.PROCESSING, PatientStatus.ON_HOLD, ago(500));

        Dashboard d = dashboard.build(DashboardFilter.all());

        assertEquals(1, d.overdue().size());
        assertEquals(1, d.onHold());
        assertEquals(c.getId(), d.overdue().get(0).record().getId());
    }

    @Test
    void aPolicyForOneSiteDoesNotJudgeAnotherSite() {
        SlaPolicyEntity p = policy(SlaStage.PROCESSING, 1, ClockMode.CALENDAR, null);
        p.setSiteName("Main");
        policies.save(p);

        CaseRecordEntity other = caseAt("OTHER", PatientStatus.PROCESSING, "Elsewhere");
        transition(other, PatientStatus.UPCOMING, PatientStatus.PROCESSING, ago(50));

        assertTrue(dashboard.build(DashboardFilter.all()).overdue().isEmpty());
        assertTrue(dashboard.build(new DashboardFilter("elsewhere", null, null)).overdue().isEmpty());
        assertEquals(0, dashboard.build(new DashboardFilter("main", null, null)).casesConsidered());
    }

    @Test
    void businessHourTargetsIgnoreNightsAndWeekends() {
        BusinessCalendarEntity cal = new BusinessCalendarEntity();
        cal.setName("Weekdays");
        cal.setTimeZone("America/Chicago");
        cal.setWorkDays("MON,TUE,WED,THU,FRI");
        cal.setDayStart(LocalTime.of(8, 0));
        cal.setDayEnd(LocalTime.of(17, 0));
        cal = calendars.save(cal);
        policy(SlaStage.PROCESSING, 8, ClockMode.BUSINESS, cal.getId());

        // entered Tuesday 16:00 Chicago; now is Wednesday 15:00: 1 h + 7 h = 8 working hours (overdue). A calendar-time
        // target of the same size would have been overdue long before.
        CaseRecordEntity c = caseAt("BIZ", PatientStatus.PROCESSING, "Main");
        Instant entered = LocalDateTime.of(2026, 10, 13, 16, 0).atZone(ZoneId.of("America/Chicago")).toInstant();
        transition(c, PatientStatus.UPCOMING, PatientStatus.PROCESSING, entered);

        Dashboard d = dashboard.build(DashboardFilter.all());

        assertEquals(1, d.overdue().size());
        assertEquals(Duration.ofHours(8), d.overdue().get(0).evaluation().elapsed());
        assertTrue(d.businessCalendarUsed());
    }

    // ------------------------------------------------------------ finished cases

    private CaseRecordEntity completedCase(String suffix, String site, int processingHours, boolean withHistory) {
        CaseRecordEntity c = caseAt(suffix, PatientStatus.COMPLETED, site);
        LocalDateTime completed = LocalDateTime.of(2026, 10, 9, 12, 0);
        c.setCompletedDate(completed);
        c.setProcessedDate(completed.minusHours(2));
        cases.save(c);

        if (withHistory) {
            Instant done = completed.atZone(ZoneId.systemDefault()).toInstant();
            Instant processed = done.minus(Duration.ofHours(2));
            Instant started = processed.minus(Duration.ofHours(processingHours));
            transition(c, null, PatientStatus.UPCOMING, started.minus(Duration.ofHours(30)));
            transition(c, PatientStatus.UPCOMING, PatientStatus.ACQUIRED, started.minus(Duration.ofHours(1)));
            transition(c, PatientStatus.ACQUIRED, PatientStatus.PROCESSING, started);
            transition(c, PatientStatus.PROCESSING, PatientStatus.PROCESSED, processed);
            transition(c, PatientStatus.PROCESSED, PatientStatus.COMPLETED, done);
        }

        return c;
    }

    @Test
    void averagesAndMediansUseOnlyCasesWhoseDurationsAreKnownAndUnknownOnesAreCounted() {
        completedCase("C1", "Main", 4, true);
        completedCase("C2", "Main", 6, true);
        completedCase("C3", "Main", 20, true);
        completedCase("OLD", "Main", 0, false); // completed before history was recorded: only its stored dates survive

        Dashboard d = dashboard.build(DashboardFilter.all());

        var processing = d.stages().stream().filter(s -> s.stage() == SlaStage.PROCESSING).findFirst().orElseThrow();
        assertEquals(3, processing.calendar().count());
        assertEquals(Duration.ofHours(6), processing.calendar().median());
        assertEquals(Duration.ofHours(10), processing.calendar().mean());
        assertEquals(1, processing.unknown(), "the case with no history is counted as unknown, not as zero");
        assertEquals(4, d.completedCases());

        var processedToCompleted = d.stages().stream().filter(s -> s.stage() == SlaStage.PROCESSED).findFirst().orElseThrow();
        assertEquals(Duration.ofHours(2), processedToCompleted.calendar().median());
        assertEquals(4, processedToCompleted.calendar().count() + processedToCompleted.partial() + processedToCompleted.unknown());

        assertEquals(SlaStage.PROCESSING, d.bottlenecks().get(0).stage(), "the stage with the longest median is the first bottleneck");
    }

    @Test
    void completedCasesAreCountedPerSiteAndPerWeekAndAGapInHistoryNeverBendsASitesTurnaround() {
        completedCase("A", "Main", 4, true);
        completedCase("B", "Main", 8, true);
        completedCase("C", "Other", 10, true);
        completedCase("OLD", "Main", 0, false); // no recorded history: counted as completed, but not measured

        Dashboard d = dashboard.build(DashboardFilter.all());

        assertEquals(2, d.sites().size());
        var main = d.sites().stream().filter(s -> s.site().equals("Main")).findFirst().orElseThrow();
        assertEquals(3, main.completed());
        assertEquals(2, main.total().count(), "only the two cases with a recorded history enter the turnaround figure");
        var other = d.sites().stream().filter(s -> s.site().equals("Other")).findFirst().orElseThrow();
        assertEquals(1, other.completed());
        assertEquals(Duration.ofHours(13), other.total().median(), "10 h processing + 2 h to processed + 1 h acquired to processing");

        // all four were completed on Friday 9 October 2026, in the week that starts Monday 5 October
        assertEquals(List.of(new SlaDashboardService.WeekCount(LocalDate.of(2026, 10, 5), 4)), d.weeklyCompletions());
    }

    @Test
    void theCompletionDateRangeAndSiteFilterNarrowTheStatistics() {
        completedCase("A", "Main", 4, true);
        completedCase("B", "Other", 10, true);

        assertEquals(1, dashboard.build(new DashboardFilter("Main", null, null)).completedCases());
        assertEquals(2, dashboard.build(new DashboardFilter(null, LocalDate.of(2026, 10, 9), LocalDate.of(2026, 10, 9))).completedCases());
        assertEquals(0, dashboard.build(new DashboardFilter(null, LocalDate.of(2026, 11, 1), null)).completedCases());
    }

    @Test
    void policyOutcomesForFinishedCasesAreCountedAsMetOrMissed() {
        policy(SlaStage.PROCESSING, 8, ClockMode.CALENDAR, null);
        completedCase("FAST", "Main", 4, true);
        completedCase("SLOW", "Main", 12, true);

        var processing = dashboard.build(DashboardFilter.all()).stages().stream()
                .filter(s -> s.stage() == SlaStage.PROCESSING).findFirst().orElseThrow();

        assertEquals(1, processing.met());
        assertEquals(1, processing.missed());
    }

    @Test
    void vendorsAreComparedOnTheirOwnTurnaroundWithPendingAndErrorCounts() {
        CaseRecordEntity a = completedCase("VA", "Main", 6, true);
        vendor(a, Vendor.IMEKA, ThirdPartyStatus.SENT, ago(200));
        vendor(a, Vendor.IMEKA, ThirdPartyStatus.COMPLETED, ago(198));
        CaseRecordEntity b = completedCase("VB", "Main", 6, true);
        vendor(b, Vendor.IMEKA, ThirdPartyStatus.SENT, ago(200));
        vendor(b, Vendor.IMEKA, ThirdPartyStatus.COMPLETED, ago(194));

        CaseRecordEntity open = caseAt("OPEN", PatientStatus.PROCESSING, "Main");
        transition(open, PatientStatus.UPCOMING, PatientStatus.PROCESSING, ago(5));
        vendor(open, Vendor.DURAMAP, ThirdPartyStatus.SENT, ago(3));
        open.setNeuroreaderStatus(ThirdPartyStatus.ERROR);
        cases.save(open);

        Dashboard d = dashboard.build(DashboardFilter.all());

        var imeka = d.vendors().stream().filter(v -> v.vendor() == Vendor.IMEKA).findFirst().orElseThrow();
        var duramap = d.vendors().stream().filter(v -> v.vendor() == Vendor.DURAMAP).findFirst().orElseThrow();
        var neuro = d.vendors().stream().filter(v -> v.vendor() == Vendor.NEUROREADER).findFirst().orElseThrow();

        assertEquals(2, imeka.calendar().count());
        assertEquals(Duration.ofHours(4), imeka.calendar().median());
        assertEquals(1, duramap.pending());
        assertEquals(0, duramap.calendar().count());
        assertEquals(1, neuro.errors());
        assertNull(neuro.calendar().median());
    }

    // ------------------------------------------------------------ access

    @Test
    @WithMockUser(username = "nobody", roles = "NOBODY")
    void accountsWithoutAnApplicationRoleCannotSeeTheDashboard() {
        assertThrows(AccessDeniedException.class, () -> dashboard.build(DashboardFilter.all()));
    }
}
