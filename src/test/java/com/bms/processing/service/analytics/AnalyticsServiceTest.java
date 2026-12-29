package com.bms.processing.service.analytics;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.service.analytics.AnalyticsService.IssueWeek;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.sla.SlaDashboardService.Dashboard;
import com.bms.processing.service.sla.SlaDashboardService.DashboardFilter;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Historical figures: the week bucketing is pure, and the page is for administrators only. */
@SpringJUnitConfig(AnalyticsServiceTest.Config.class)
class AnalyticsServiceTest {

    static final SlaDashboardService dashboardService = mock(SlaDashboardService.class);
    static final CaseIssueRepository issues = mock(CaseIssueRepository.class);
    static final com.bms.processing.service.CaseRecordService caseRecordService = mock(com.bms.processing.service.CaseRecordService.class);
    static final com.bms.processing.service.sla.CaseTurnaroundService turnaroundService =
            mock(com.bms.processing.service.sla.CaseTurnaroundService.class);

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean("access")
        AccessPolicy access() {
            return new AccessPolicy(true);
        }

        @Bean
        AnalyticsService analytics() {
            // Wednesday 14 October 2026
            return new AnalyticsService(dashboardService, issues, caseRecordService, turnaroundService,
                    new MutableClock(Instant.parse("2026-10-14T20:00:00Z")));
        }
    }

    // ------------------------------------------------------------ turnaround figures

    private static Instant chicago(int day, int hour) {
        return java.time.ZonedDateTime.of(2026, 10, day, hour, 0, 0, 0, com.bms.processing.service.sla.PrismBusinessCalendar.ZONE).toInstant();
    }

    private static com.bms.processing.service.sla.CaseTurnaround.Result done(int stopDay, long actionableHours, long blockedHours, Boolean met, boolean derived) {
        return new com.bms.processing.service.sla.CaseTurnaround.Result(com.bms.processing.service.sla.CaseTurnaround.Phase.DONE,
                chicago(stopDay - 3, 8), chicago(stopDay, 12), java.time.Duration.ofHours(actionableHours + blockedHours),
                java.time.Duration.ofHours(blockedHours), java.time.Duration.ofHours(actionableHours), chicago(stopDay, 18), false, false, met, derived);
    }

    private static com.bms.processing.service.sla.CaseTurnaround.Result live(com.bms.processing.service.sla.CaseTurnaround.Phase phase, boolean overdue) {
        return new com.bms.processing.service.sla.CaseTurnaround.Result(phase, chicago(14, 8), null, java.time.Duration.ofHours(5),
                java.time.Duration.ZERO, java.time.Duration.ofHours(5), chicago(16, 18), phase == com.bms.processing.service.sla.CaseTurnaround.Phase.PAUSED,
                overdue, null, false);
    }

    @Test
    void finishedCasesAreCountedAgainstTheTargetWithBlockedTimeKeptApart() {
        var t = AnalyticsService.summarize(List.of(done(20, 24, 0, true, false), done(21, 36, 8, false, false), done(22, 28, 10, true, true)), null, null);

        assertEquals(3, t.finished());
        assertEquals(2, t.met());
        assertEquals(1, t.missed());
        assertEquals(java.time.Duration.ofHours(28), t.actionable().median(), "median of 24, 28 and 36 actionable hours");
        assertEquals(java.time.Duration.ofHours(18), t.totalBlocked());
        assertEquals(2, t.finishedWithBlockedTime());
        assertEquals(1, t.blockedTimeDerived());
    }

    @Test
    void theDateRangeSelectsFinishedCasesByTheDayTheyWereProcessedInChicago() {
        var t = AnalyticsService.summarize(List.of(done(20, 24, 0, true, false), done(21, 36, 0, false, false), done(22, 28, 0, true, false)),
                LocalDate.of(2026, 10, 21), LocalDate.of(2026, 10, 21));

        assertEquals(1, t.finished());
        assertEquals(1, t.missed());
    }

    @Test
    void casesInProgressAreCountedLiveAndIgnoreTheDateRange() {
        var running = live(com.bms.processing.service.sla.CaseTurnaround.Phase.RUNNING, false);
        var overdue = live(com.bms.processing.service.sla.CaseTurnaround.Phase.RUNNING, true);
        var paused = live(com.bms.processing.service.sla.CaseTurnaround.Phase.PAUSED, false);

        var t = AnalyticsService.summarize(List.of(running, overdue, paused), LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 2));

        assertEquals(0, t.finished());
        assertEquals(1, t.overdueNow());
        assertEquals(1, t.blockedNow());
    }

    @Test
    void casesWhoseStartWasNeverRecordedAreCountedAsUnknownNotGuessed() {
        var unknown = new com.bms.processing.service.sla.CaseTurnaround.Result(com.bms.processing.service.sla.CaseTurnaround.Phase.UNKNOWN,
                null, null, java.time.Duration.ZERO, java.time.Duration.ZERO, java.time.Duration.ZERO, null, false, false, null, false);

        var t = AnalyticsService.summarize(List.of(unknown, unknown), null, null);

        assertEquals(2, t.unknown());
        assertEquals(0, t.finished());
        assertEquals(0, t.overdueNow());
    }

    @Test
    void casesThatAreNotStartedAddNothing() {
        var t = AnalyticsService.summarize(List.of(new com.bms.processing.service.sla.CaseTurnaround.Result(
                com.bms.processing.service.sla.CaseTurnaround.Phase.NOT_STARTED, null, null, java.time.Duration.ZERO, java.time.Duration.ZERO,
                java.time.Duration.ZERO, null, false, false, null, false)), null, null);

        assertEquals(0, t.finished() + t.unknown() + t.overdueNow() + t.blockedNow());
    }

    @Autowired AnalyticsService service;

    private static CaseIssueEntity issue(LocalDateTime at, boolean blocking) {
        CaseIssueEntity i = new CaseIssueEntity();
        i.setCreatedAt(at);
        i.setBlocking(blocking);
        return i;
    }

    // ------------------------------------------------------------ the week buckets

    @Test
    void everyWeekOfTheWindowHasARowOldestFirstAndAnEmptyWeekIsAZero() {
        List<IssueWeek> weeks = AnalyticsService.weekly(List.of(), LocalDate.of(2026, 10, 14), 4);

        assertEquals(List.of(LocalDate.of(2026, 9, 21), LocalDate.of(2026, 9, 28), LocalDate.of(2026, 10, 5), LocalDate.of(2026, 10, 12)),
                weeks.stream().map(IssueWeek::weekStart).toList());
        assertEquals(0, weeks.stream().mapToInt(IssueWeek::raised).sum());
    }

    @Test
    void issuesAreCountedInTheWeekTheyWereRaisedAndBlockingOnesSeparately() {
        List<IssueWeek> weeks = AnalyticsService.weekly(List.of(
                issue(LocalDateTime.of(2026, 10, 12, 0, 0), true),      // Monday, first moment of the week
                issue(LocalDateTime.of(2026, 10, 14, 9, 0), false),
                issue(LocalDateTime.of(2026, 10, 11, 23, 59), true),    // Sunday: the week before
                issue(LocalDateTime.of(2026, 10, 6, 8, 0), true)
        ), LocalDate.of(2026, 10, 14), 3);

        assertEquals(new IssueWeek(LocalDate.of(2026, 9, 28), 0, 0), weeks.get(0));
        assertEquals(new IssueWeek(LocalDate.of(2026, 10, 5), 2, 2), weeks.get(1));
        assertEquals(new IssueWeek(LocalDate.of(2026, 10, 12), 2, 1), weeks.get(2));
    }

    @Test
    void issuesOutsideTheWindowAndWithoutATimeAreIgnored() {
        List<IssueWeek> weeks = AnalyticsService.weekly(List.of(
                issue(LocalDateTime.of(2025, 1, 1, 0, 0), true),
                issue(null, true),
                issue(LocalDateTime.of(2026, 12, 1, 0, 0), true)
        ), LocalDate.of(2026, 10, 14), 3);

        assertEquals(0, weeks.stream().mapToInt(IssueWeek::raised).sum());
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorGetsTheReportBuiltFromTheDashboardAndTheIssueTrend() {
        Dashboard dashboard = new Dashboard(Instant.parse("2026-10-14T20:00:00Z"), 0, List.of(), List.of(), 0, 0, List.of(), List.of(),
                List.of(), 0, false);
        when(dashboardService.build(any())).thenReturn(dashboard);
        when(issues.findCreatedSince(any())).thenReturn(List.of(issue(LocalDateTime.of(2026, 10, 13, 10, 0), true)));

        var report = service.build(DashboardFilter.all());

        assertEquals(dashboard, report.dashboard());
        assertEquals(AnalyticsService.TREND_WEEKS, report.errorTrend().size());
        assertEquals(1, report.errorTrend().get(report.errorTrend().size() - 1).raised());
    }

    @Test
    @WithMockUser(username = "sys", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorAloneCannotOpenAnalyticsBecauseItCoversPatientCases() {
        assertThrows(AccessDeniedException.class, () -> service.build(DashboardFilter.all()));
    }

    @Test
    @WithMockUser(username = "nurse", roles = {"USER", "VIEWER"})
    void clinicalRolesCannotOpenAnalytics() {
        assertThrows(AccessDeniedException.class, () -> service.build(DashboardFilter.all()));
    }
}
