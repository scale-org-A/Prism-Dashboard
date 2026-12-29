package com.bms.processing.service.sla;

import com.bms.processing.entity.BusinessCalendarEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
import com.bms.processing.repository.BusinessCalendarHolidayRepository;
import com.bms.processing.repository.BusinessCalendarRepository;
import com.bms.processing.repository.SlaPolicyRepository;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.sla.BusinessTime.Calendar;
import com.bms.processing.service.sla.Metric.Basis;
import com.bms.processing.service.sla.SlaEvaluator.Evaluation;
import com.bms.processing.service.sla.SlaEvaluator.State;
import com.bms.processing.service.sla.SlaStats.Summary;
import com.bms.processing.service.sla.TurnaroundCalculator.Turnaround;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Turnaround and SLA figures for the dashboard.
 *
 * Open cases are judged against the most specific policy that applies; finished cases feed the averages, medians,
 * bottleneck ranking and vendor comparison. Only durations that are KNOWN enter an average; partial and unknown ones are
 * counted and shown next to it, so a gap in history can lower the number of cases measured but never bend the result.
 */
@Service
public class SlaDashboardService {

    public record DashboardFilter(String siteName, LocalDate completedFrom, LocalDate completedTo) {
        public static DashboardFilter all() {
            return new DashboardFilter(null, null, null);
        }
    }

    /** One open case against one policy. */
    public record InFlightItem(CaseRecordEntity record, SlaStage stage, Vendor vendor, SlaPolicyEntity policy, Evaluation evaluation) {
    }

    public record StageSummary(SlaStage stage, String label, Summary calendar, Summary business, int partial, int unknown, int met, int missed) {
    }

    public record VendorSummary(Vendor vendor, Summary calendar, int pending, int errors, int unknown) {
    }

    /** Completed cases of one site and how long their total turnaround took (only fully recorded durations enter the figure). */
    public record SiteSummary(String site, int completed, Summary total) {
    }

    /** Cases completed in the week that starts on {@code weekStart} (a Monday), by their recorded completion date. */
    public record WeekCount(LocalDate weekStart, int completed) {
    }

    public record Dashboard(
            Instant generatedAt,
            int casesConsidered,
            List<InFlightItem> overdue,
            List<InFlightItem> approaching,
            int inFlightWithoutDeadline,
            int onHold,
            List<StageSummary> stages,
            List<StageSummary> bottlenecks,
            List<VendorSummary> vendors,
            int completedCases,
            boolean businessCalendarUsed,
            List<SiteSummary> sites,
            List<WeekCount> weeklyCompletions
    ) {
        /** The figures that existed before the site and weekly breakdowns. */
        public Dashboard(
                Instant generatedAt,
                int casesConsidered,
                List<InFlightItem> overdue,
                List<InFlightItem> approaching,
                int inFlightWithoutDeadline,
                int onHold,
                List<StageSummary> stages,
                List<StageSummary> bottlenecks,
                List<VendorSummary> vendors,
                int completedCases,
                boolean businessCalendarUsed
        ) {
            this(generatedAt, casesConsidered, overdue, approaching, inFlightWithoutDeadline, onHold, stages, bottlenecks,
                    vendors, completedCases, businessCalendarUsed, List.of(), List.of());
        }
    }

    private static final Set<PatientStatus> OPEN = Set.of(PatientStatus.UPCOMING, PatientStatus.VERIFYING,
            PatientStatus.ACQUIRED, PatientStatus.PROCESSING, PatientStatus.PROCESSED);
    private static final Set<PatientStatus> HOLD = Set.of(PatientStatus.ON_HOLD, PatientStatus.MISSING_DATA,
            PatientStatus.RESCAN_REQUIRED, PatientStatus.REPORT_CORRECTION_REQUIRED);

    private final CaseRecordService caseRecordService;
    private final CaseHistoryAssembler assembler;
    private final SlaPolicyRepository policyRepository;
    private final BusinessCalendarRepository calendarRepository;
    private final BusinessCalendarHolidayRepository holidayRepository;
    private final Clock clock;

    public SlaDashboardService(
            CaseRecordService caseRecordService,
            CaseHistoryAssembler assembler,
            SlaPolicyRepository policyRepository,
            BusinessCalendarRepository calendarRepository,
            BusinessCalendarHolidayRepository holidayRepository,
            Clock clock
    ) {
        this.caseRecordService = caseRecordService;
        this.assembler = assembler;
        this.policyRepository = policyRepository;
        this.calendarRepository = calendarRepository;
        this.holidayRepository = holidayRepository;
        this.clock = clock;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Dashboard build(DashboardFilter filter) {
        Instant now = clock.instant();
        ZoneId zone = clock.getZone();

        List<CaseRecordEntity> all = caseRecordService.findAll().stream()
                .filter(c -> filter.siteName() == null || filter.siteName().isBlank()
                        || (c.getSiteName() != null && c.getSiteName().trim().equalsIgnoreCase(filter.siteName().trim())))
                .toList();

        Map<Long, CaseHistory> histories = assembler.assemble(all);
        List<SlaPolicyEntity> policies = policyRepository.findByEnabledTrue();
        Calendars calendars = new Calendars();
        Calendar defaultCalendar = calendars.defaultCalendar();

        List<InFlightItem> overdue = new ArrayList<>();
        List<InFlightItem> approaching = new ArrayList<>();
        int noDeadline = 0;
        int onHold = 0;

        Map<SlaStage, List<Duration>> wall = new EnumMap<>(SlaStage.class);
        Map<SlaStage, List<Duration>> work = new EnumMap<>(SlaStage.class);
        Map<SlaStage, int[]> counters = new EnumMap<>(SlaStage.class); // partial, unknown, met, missed
        Map<Vendor, List<Duration>> vendorWall = new EnumMap<>(Vendor.class);
        Map<Vendor, int[]> vendorCounters = new EnumMap<>(Vendor.class); // pending, errors, unknown

        for (Vendor v : Vendor.values()) {
            vendorWall.put(v, new ArrayList<>());
            vendorCounters.put(v, new int[3]);
        }

        for (SlaStage s : List.of(SlaStage.ACQUIRED, SlaStage.PROCESSING, SlaStage.THIRD_PARTY, SlaStage.PROCESSED, SlaStage.TOTAL)) {
            wall.put(s, new ArrayList<>());
            work.put(s, new ArrayList<>());
            counters.put(s, new int[4]);
        }

        int completed = 0;
        Map<String, List<Duration>> siteTotals = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<String, Integer> siteCompleted = new java.util.TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        Map<LocalDate, Integer> weekly = new java.util.TreeMap<>();

        for (CaseRecordEntity c : all) {
            CaseHistory history = histories.get(c.getId());
            PatientStatus status = c.getPatientStatus();

            if (status == null) {
                continue;
            }

            Turnaround t = TurnaroundCalculator.compute(history, defaultCalendar, now);

            // vendor error counts for any open or finished case
            for (Vendor v : Vendor.values()) {
                if (statusOf(c, v) == ThirdPartyStatus.ERROR) {
                    vendorCounters.get(v)[1]++;
                }
            }

            if (HOLD.contains(status)) {
                onHold++;
                continue;
            }

            if (OPEN.contains(status)) {
                List<InFlightItem> items = evaluateOpen(c, history, t, policies, calendars, now, zone);

                if (items.stream().allMatch(i -> i.evaluation().state() == State.UNKNOWN)) {
                    noDeadline++;
                }

                for (InFlightItem item : items) {
                    if (item.evaluation().state() == State.OVERDUE) {
                        overdue.add(item);
                    } else if (item.evaluation().state() == State.APPROACHING) {
                        approaching.add(item);
                    }
                }

                for (Vendor v : Vendor.values()) {
                    if (t.vendorTurnaround().get(v).ongoing()) {
                        vendorCounters.get(v)[0]++;
                    }
                }

                continue;
            }

            if (status == PatientStatus.COMPLETED && inRange(c, filter, zone)) {
                completed++;

                String site = c.getSiteName() == null || c.getSiteName().isBlank() ? "(no site)" : c.getSiteName().trim();
                siteCompleted.merge(site, 1, Integer::sum);
                siteTotals.computeIfAbsent(site, k -> new ArrayList<>());

                if (t.totalTurnaround().basis() == Basis.KNOWN && t.totalTurnaround().calendar() != null) {
                    siteTotals.get(site).add(t.totalTurnaround().calendar());
                }

                if (c.getCompletedDate() != null) {
                    weekly.merge(c.getCompletedDate().atZone(zone).toLocalDate().with(java.time.temporal.TemporalAdjusters
                            .previousOrSame(java.time.DayOfWeek.MONDAY)), 1, Integer::sum);
                }

                record(SlaStage.ACQUIRED, t.timeToStartProcessing(), c, policies, wall, work, counters, calendars);
                record(SlaStage.PROCESSING, t.timeInProcessing(), c, policies, wall, work, counters, calendars);
                record(SlaStage.THIRD_PARTY, t.timeAwaitingThirdParty(), c, policies, wall, work, counters, calendars);
                record(SlaStage.PROCESSED, t.timeProcessedToCompleted(), c, policies, wall, work, counters, calendars);
                record(SlaStage.TOTAL, t.totalTurnaround(), c, policies, wall, work, counters, calendars);

                for (Vendor v : Vendor.values()) {
                    Metric m = t.vendorTurnaround().get(v);

                    if (m.basis() == Basis.KNOWN && !m.ongoing()) {
                        vendorWall.get(v).add(m.calendar());
                    } else if (m.basis() == Basis.UNKNOWN && statusOf(c, v) != null && statusOf(c, v) != ThirdPartyStatus.NOT_SENT) {
                        vendorCounters.get(v)[2]++;
                    }
                }
            }
        }

        Comparator<InFlightItem> worst = Comparator.comparing((InFlightItem i) -> i.evaluation().percentUsed()).reversed();
        overdue.sort(worst);
        approaching.sort(worst);

        List<StageSummary> stages = new ArrayList<>();

        for (SlaStage s : wall.keySet()) {
            int[] n = counters.get(s);
            stages.add(new StageSummary(s, label(s), SlaStats.of(wall.get(s)), SlaStats.of(work.get(s)), n[0], n[1], n[2], n[3]));
        }

        List<StageSummary> bottlenecks = stages.stream()
                .filter(s -> s.stage() != SlaStage.TOTAL && s.calendar().count() > 0)
                .sorted(Comparator.comparing((StageSummary s) -> s.calendar().median()).reversed())
                .toList();

        List<VendorSummary> vendors = new ArrayList<>();

        for (Vendor v : Vendor.values()) {
            int[] n = vendorCounters.get(v);
            vendors.add(new VendorSummary(v, SlaStats.of(vendorWall.get(v)), n[0], n[1], n[2]));
        }

        List<SiteSummary> sites = siteCompleted.entrySet().stream()
                .map(e -> new SiteSummary(e.getKey(), e.getValue(), SlaStats.of(siteTotals.get(e.getKey()))))
                .toList();
        List<WeekCount> weeks = weekly.entrySet().stream().map(e -> new WeekCount(e.getKey(), e.getValue())).toList();

        return new Dashboard(now, all.size(), overdue, approaching, noDeadline, onHold, stages, bottlenecks, vendors,
                completed, defaultCalendar != null, sites, weeks);
    }

    // ------------------------------------------------------------------ open cases

    private List<InFlightItem> evaluateOpen(
            CaseRecordEntity c,
            CaseHistory history,
            Turnaround t,
            List<SlaPolicyEntity> policies,
            Calendars calendars,
            Instant now,
            ZoneId zone
    ) {
        List<InFlightItem> items = new ArrayList<>();
        SlaStage stage = switch (c.getPatientStatus()) {
            case UPCOMING, VERIFYING -> SlaStage.UPCOMING;
            case ACQUIRED -> SlaStage.ACQUIRED;
            case PROCESSING -> SlaStage.PROCESSING;
            case PROCESSED -> SlaStage.PROCESSED;
            default -> null;
        };

        Transition last = history.transitions().isEmpty() ? null : history.transitions().get(history.transitions().size() - 1);
        boolean currentKnown = last != null && last.to() == c.getPatientStatus();

        if (stage != null) {
            add(items, c, stage, null, policies, calendars, currentKnown ? last.at() : null, currentKnown ? last.provenance() : null, now, zone);
        }

        if (stage == SlaStage.ACQUIRED || stage == SlaStage.PROCESSING || stage == SlaStage.PROCESSED) {
            Transition acquired = history.transitions().stream().filter(x -> x.to() == PatientStatus.ACQUIRED).findFirst().orElse(null);

            add(items, c, SlaStage.TOTAL, null, policies, calendars, acquired == null ? null : acquired.at(),
                    acquired == null ? null : acquired.provenance(), now, zone);
        }

        for (Vendor v : Vendor.values()) {
            VendorEvent pending = pendingSend(history, v);

            if (pending != null) {
                add(items, c, SlaStage.THIRD_PARTY, v, policies, calendars, pending.at(), pending.provenance(), now, zone);
            }
        }

        return items;
    }

    private void add(
            List<InFlightItem> items,
            CaseRecordEntity c,
            SlaStage stage,
            Vendor vendor,
            List<SlaPolicyEntity> policies,
            Calendars calendars,
            Instant enteredAt,
            Provenance provenance,
            Instant now,
            ZoneId zone
    ) {
        var policy = SlaPolicyResolver.resolve(policies, stage, vendor, c.getSiteName(), c.getOwnerGroup());

        if (policy.isEmpty()) {
            return;
        }

        Calendar calendar = policy.get().getClockMode() == ClockMode.BUSINESS ? calendars.byId(policy.get().getCalendarId()) : null;
        Evaluation evaluation = SlaEvaluator.evaluate(policy.get(), calendar, enteredAt, provenance, now, zone);

        items.add(new InFlightItem(c, stage, vendor, policy.get(), evaluation));
    }

    /** The last SENT for a vendor that has no later result, or null. */
    private static VendorEvent pendingSend(CaseHistory history, Vendor vendor) {
        List<VendorEvent> mine = history.vendorEvents().stream()
                .filter(e -> e.vendor() == vendor).sorted(Comparator.comparing(VendorEvent::at)).toList();

        if (mine.isEmpty()) {
            return null;
        }

        VendorEvent last = mine.get(mine.size() - 1);

        return last.to() == ThirdPartyStatus.SENT ? last : null;
    }

    // ------------------------------------------------------------------ finished cases

    private void record(
            SlaStage stage,
            Metric metric,
            CaseRecordEntity c,
            List<SlaPolicyEntity> policies,
            Map<SlaStage, List<Duration>> wall,
            Map<SlaStage, List<Duration>> work,
            Map<SlaStage, int[]> counters,
            Calendars calendars
    ) {
        int[] n = counters.get(stage);

        if (metric.basis() == Basis.UNKNOWN || metric.calendar() == null) {
            n[1]++;
            return;
        }

        if (metric.basis() == Basis.PARTIAL) {
            n[0]++;
            return;
        }

        wall.get(stage).add(metric.calendar());

        if (metric.business() != null) {
            work.get(stage).add(metric.business());
        }


        var policy = SlaPolicyResolver.resolve(policies, stage, null, c.getSiteName(), c.getOwnerGroup());

        if (policy.isPresent() && stage != SlaStage.THIRD_PARTY) {
            Metric measured = metric;

            if (policy.get().getClockMode() == ClockMode.BUSINESS && measured.business() == null) {
                return; // no calendar: cannot judge a working-time target
            }

            Boolean met = SlaEvaluator.met(policy.get(), measured);

            if (met != null) {
                n[met ? 2 : 3]++;
            }
        }
    }

    private boolean inRange(CaseRecordEntity c, DashboardFilter filter, ZoneId zone) {
        if (filter.completedFrom() == null && filter.completedTo() == null) {
            return true;
        }

        if (c.getCompletedDate() == null) {
            return false; // completion time unknown: cannot be placed in a date range
        }

        LocalDate day = c.getCompletedDate().atZone(zone).toLocalDate();

        return (filter.completedFrom() == null || !day.isBefore(filter.completedFrom()))
                && (filter.completedTo() == null || !day.isAfter(filter.completedTo()));
    }

    private static ThirdPartyStatus statusOf(CaseRecordEntity c, Vendor v) {
        return switch (v) {
            case IMEKA -> c.getImekaStatus();
            case DURAMAP -> c.getDuramapStatus();
            case NEUROREADER -> c.getNeuroreaderStatus();
        };
    }

    private static String label(SlaStage s) {
        return switch (s) {
            case UPCOMING -> "Waiting for images";
            case ACQUIRED -> "Acquired to processing";
            case PROCESSING -> "In processing";
            case THIRD_PARTY -> "Awaiting third parties";
            case PROCESSED -> "Processed to completed";
            case TOTAL -> "Total turnaround";
        };
    }

    /** Loads each calendar once per dashboard build. */
    private final class Calendars {

        private final Map<Long, Calendar> cache = new HashMap<>();
        private final List<BusinessCalendarEntity> active = calendarRepository.findByActiveTrueOrderByNameAsc();

        Calendar defaultCalendar() {
            return active.isEmpty() ? null : byId(active.get(0).getId());
        }

        Calendar byId(Long id) {
            if (id == null) {
                return null;
            }

            return cache.computeIfAbsent(id, key -> calendarRepository.findById(key)
                    .map(e -> CalendarFactory.toCalendar(e, holidayRepository.findByCalendarIdOrderByHolidayDateAsc(key)))
                    .orElse(null));
        }
    }
}
