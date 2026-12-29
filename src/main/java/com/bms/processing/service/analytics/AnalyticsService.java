package com.bms.processing.service.analytics;

import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import com.bms.processing.service.sla.CaseTurnaroundService;
import com.bms.processing.service.sla.PrismBusinessCalendar;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.sla.SlaStats;
import com.bms.processing.service.sla.SlaDashboardService.Dashboard;
import com.bms.processing.service.sla.SlaDashboardService.DashboardFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Historical performance for the Analytics page (administrators). Live operational state (what is overdue right now) belongs
 * on the Summary page; this service answers "how have we done": throughput, turnaround, SLA compliance, vendors, sites and
 * error trends. The turnaround and SLA figures come from {@link SlaDashboardService}, so there is one definition of each.
 */
@Service
public class AnalyticsService {

    /** Issues raised in the week that starts on {@code weekStart} (a Monday), and how many of them blocked the case. */
    public record IssueWeek(LocalDate weekStart, int raised, int blocking) {
    }

    /**
     * Case turnaround against the 30 operating hour target (acquired to processed), with blocked time kept apart so the
     * figure is fair: {@code actionable} is the time that counted against the target, {@code elapsed} the whole operating time.
     *
     * @param finished                 cases that reached processed in the range and whose start and stop were recorded
     * @param finishedWithBlockedTime  how many of those spent some operating time blocked
     * @param blockedTimeDerived       how many of those have blocked time worked out from issue timestamps, not recorded
     * @param unknown                  cases in or past processing whose start was not recorded: never guessed
     * @param overdueNow               cases in progress and past their actionable deadline right now (blocked ones excluded)
     * @param blockedNow               cases in progress and paused by a blocking issue right now
     */
    public record Turnaround(
            int finished, int met, int missed,
            SlaStats.Summary actionable, SlaStats.Summary elapsed,
            Duration totalBlocked, int finishedWithBlockedTime, int blockedTimeDerived,
            int unknown, int overdueNow, int blockedNow
    ) {
    }

    public record Report(Dashboard dashboard, List<IssueWeek> errorTrend, int trendWeeks, Turnaround turnaround) {
    }

    /** How many weeks of error trend are shown. */
    public static final int TREND_WEEKS = 12;

    private final SlaDashboardService dashboardService;
    private final CaseIssueRepository issues;
    private final CaseRecordService caseRecordService;
    private final CaseTurnaroundService turnaroundService;
    private final Clock clock;

    public AnalyticsService(
            SlaDashboardService dashboardService,
            CaseIssueRepository issues,
            CaseRecordService caseRecordService,
            CaseTurnaroundService turnaroundService,
            Clock clock
    ) {
        this.dashboardService = dashboardService;
        this.issues = issues;
        this.caseRecordService = caseRecordService;
        this.turnaroundService = turnaroundService;
        this.clock = clock;
    }

    @PreAuthorize("@access.isAdmin(authentication)")
    public Report build(DashboardFilter filter) {
        LocalDate today = LocalDate.now(clock);
        LocalDate firstWeek = weekStart(today).minusWeeks(TREND_WEEKS - 1L);

        Dashboard dashboard = dashboardService.build(filter);
        List<CaseIssueEntity> raised = issues.findCreatedSince(firstWeek.atStartOfDay());

        List<CaseRecordEntity> cases = caseRecordService.findAll().stream()
                .filter(c -> filter.siteName() == null || filter.siteName().isBlank()
                        || (c.getSiteName() != null && c.getSiteName().trim().equalsIgnoreCase(filter.siteName().trim())))
                .toList();
        Map<Long, Result> results = turnaroundService.forCases(cases);

        return new Report(dashboard, weekly(raised, today, TREND_WEEKS), TREND_WEEKS,
                summarize(results.values().stream().toList(), filter.completedFrom(), filter.completedTo()));
    }

    /**
     * Turnaround figures over cases. A finished case counts when it was processed inside the date range (a missing range
     * counts every finished case); in-progress counts are live and ignore the range. Pure.
     */
    static Turnaround summarize(List<Result> results, LocalDate from, LocalDate to) {
        List<Duration> actionable = new ArrayList<>();
        List<Duration> elapsed = new ArrayList<>();
        Duration blocked = Duration.ZERO;
        int finished = 0;
        int met = 0;
        int missed = 0;
        int withBlocked = 0;
        int derived = 0;
        int unknown = 0;
        int overdue = 0;
        int blockedNow = 0;

        for (Result r : results) {
            switch (r.phase()) {
                case UNKNOWN -> unknown++;
                case RUNNING -> overdue += r.overdue() ? 1 : 0;
                case PAUSED -> blockedNow++;
                case DONE -> {
                    LocalDate day = r.stoppedAt().atZone(PrismBusinessCalendar.ZONE).toLocalDate();

                    if ((from != null && day.isBefore(from)) || (to != null && day.isAfter(to))) {
                        continue;
                    }

                    finished++;
                    actionable.add(r.actionable());
                    elapsed.add(r.elapsedOperating());
                    blocked = blocked.plus(r.blockedOperating());
                    withBlocked += r.blockedOperating().isZero() ? 0 : 1;
                    derived += r.blockedDerived() ? 1 : 0;

                    if (Boolean.TRUE.equals(r.metTarget())) {
                        met++;
                    } else if (Boolean.FALSE.equals(r.metTarget())) {
                        missed++;
                    }
                }
                default -> {
                }
            }
        }

        return new Turnaround(finished, met, missed, SlaStats.of(actionable), SlaStats.of(elapsed), blocked, withBlocked, derived,
                unknown, overdue, blockedNow);
    }

    /**
     * Counts issues by the week they were raised, oldest first, with a row for every week of the window (an empty week is a
     * zero, not a gap). Issues outside the window are ignored.
     */
    static List<IssueWeek> weekly(List<CaseIssueEntity> raised, LocalDate today, int weeks) {
        LocalDate first = weekStart(today).minusWeeks(weeks - 1L);
        TreeMap<LocalDate, int[]> counts = new TreeMap<>();

        for (int i = 0; i < weeks; i++) {
            counts.put(first.plusWeeks(i), new int[2]);
        }

        for (CaseIssueEntity issue : raised) {
            if (issue.getCreatedAt() == null) {
                continue;
            }

            int[] bucket = counts.get(weekStart(issue.getCreatedAt().toLocalDate()));

            if (bucket == null) {
                continue;
            }

            bucket[0]++;

            if (Boolean.TRUE.equals(issue.getBlocking())) {
                bucket[1]++;
            }
        }

        List<IssueWeek> result = new ArrayList<>();
        counts.forEach((week, n) -> result.add(new IssueWeek(week, n[0], n[1])));

        return result;
    }

    static LocalDate weekStart(LocalDate day) {
        return day.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}
