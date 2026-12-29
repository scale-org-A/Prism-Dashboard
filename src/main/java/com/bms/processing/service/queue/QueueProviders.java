package com.bms.processing.service.queue;

import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.discovery.IncomingStudyService;
import com.bms.processing.service.discovery.IncomingStudyService.Filter;
import com.bms.processing.service.discovery.IncomingStudyService.Queue;
import com.bms.processing.service.queue.QueueModel.Provider;
import com.bms.processing.service.queue.QueueModel.Row;
import com.bms.processing.service.queue.QueueModel.Severity;
import com.bms.processing.service.queue.QueueModel.Snapshot;
import com.bms.processing.service.queue.QueueModel.Target;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.sla.SlaDashboardService.DashboardFilter;
import com.bms.processing.service.sla.SlaDashboardService.InFlightItem;
import com.bms.processing.service.task.TaskService;
import com.bms.processing.service.task.TaskService.TaskFilter;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * The operational queues, one provider each. They only call secured services, so what a person sees is limited by their
 * rights. Rows are a capped sample ({@link #SAMPLE}); the count is always the real size of the queue.
 */
final class QueueProviders {

    static final int SAMPLE = 5;

    private QueueProviders() {
    }

    static String caseLabel(CaseRecordEntity c) {
        return (c.getPatientLastName() == null ? "?" : c.getPatientLastName())
                + (c.getPatientFirstName() == null || c.getPatientFirstName().isBlank() ? "" : ", " + c.getPatientFirstName())
                + (c.getPatientId() == null ? "" : " (" + c.getPatientId() + ")");
    }

    // ------------------------------------------------------------------ today and active work

    @Component
    @Order(5)
    static class TodaysStudies implements Provider {
        private final IncomingStudyService studies;
        private final java.time.Clock clock;

        TodaysStudies(IncomingStudyService studies, java.time.Clock clock) {
            this.studies = studies;
            this.clock = clock;
        }

        @Override
        public String key() {
            return "incoming-today";
        }

        @Override
        public Snapshot snapshot() {
            java.time.LocalDate today = java.time.LocalDate.now(clock);
            List<DiscoveredStudyEntity> all = studies.find(new Filter(Queue.OPEN, null, null, today, today, null));

            return new Snapshot(key(), "Incoming studies dated today", "Studies in the archives with today's study date that are still open.",
                    all.size(), Severity.NORMAL, "/upcoming",
                    all.stream().limit(SAMPLE).map(s -> new Row(
                            s.getPatientName() == null ? "(no name)" : s.getPatientName().replace("^", ", "),
                            s.getModalities() == null ? "modality not reported" : s.getModalities(), Target.STUDY, s.getId())).toList());
        }
    }

    @Component
    @Order(55)
    static class ActiveProcessing implements Provider {
        private final CaseRecordService cases;

        ActiveProcessing(CaseRecordService cases) {
            this.cases = cases;
        }

        @Override
        public String key() {
            return "active-processing";
        }

        @Override
        public Snapshot snapshot() {
            List<CaseRecordEntity> active = cases.findAll().stream()
                    .filter(c -> c.getPatientStatus() == PatientStatus.ACQUIRED || c.getPatientStatus() == PatientStatus.PROCESSING)
                    .filter(c -> !c.isPendingDeletion())
                    .toList();

            return new Snapshot(key(), "Cases in processing", "Cases that have been acquired or are with a vendor now.",
                    active.size(), Severity.NORMAL, "/processing",
                    active.stream().limit(SAMPLE).map(c -> new Row(caseLabel(c), String.valueOf(c.getPatientStatus()), Target.CASE, c.getId())).toList());
        }
    }

    // ------------------------------------------------------------------ incoming studies

    @Component
    @Order(10)
    static class ReviewRequired implements Provider {
        private final IncomingStudyService studies;

        ReviewRequired(IncomingStudyService studies) {
            this.studies = studies;
        }

        @Override
        public String key() {
            return "incoming-review";
        }

        @Override
        public Snapshot snapshot() {
            List<DiscoveredStudyEntity> all = studies.find(Filter.of(Queue.REVIEW_REQUIRED));

            return new Snapshot(key(), "Incoming studies needing review",
                    "Conflicting identifiers, several candidate cases, demographic mismatch or a possible duplicate.",
                    all.size(), all.isEmpty() ? Severity.NORMAL : Severity.ATTENTION, "/upcoming?state=NEEDS_MATCHING",
                    all.stream().limit(SAMPLE).map(s -> new Row(
                            s.getPatientName() == null ? "(no name)" : s.getPatientName().replace("^", ", "),
                            "Study " + s.getStudyDate(), Target.STUDY, s.getId())).toList());
        }
    }

    @Component
    @Order(20)
    static class Unmatched implements Provider {
        private final IncomingStudyService studies;

        Unmatched(IncomingStudyService studies) {
            this.studies = studies;
        }

        @Override
        public String key() {
            return "incoming-unmatched";
        }

        @Override
        public Snapshot snapshot() {
            List<DiscoveredStudyEntity> all = studies.find(Filter.of(Queue.UNMATCHED));

            return new Snapshot(key(), "Unmatched studies", "Studies in an archive that no case in Prism accounts for.",
                    all.size(), all.isEmpty() ? Severity.NORMAL : Severity.ATTENTION, "/upcoming?state=NEEDS_MATCHING",
                    all.stream().limit(SAMPLE).map(s -> new Row(
                            s.getPatientName() == null ? "(no name)" : s.getPatientName().replace("^", ", "),
                            "Study " + s.getStudyDate(), Target.STUDY, s.getId())).toList());
        }
    }

    @Component
    @Order(30)
    static class IncompleteTransfers implements Provider {
        private final IncomingStudyService studies;

        IncompleteTransfers(IncomingStudyService studies) {
            this.studies = studies;
        }

        @Override
        public String key() {
            return "incoming-incomplete";
        }

        @Override
        public Snapshot snapshot() {
            List<DiscoveredStudyEntity> all = studies.find(Filter.of(Queue.INCOMPLETE_TRANSFERS));

            return new Snapshot(key(), "Incomplete transfers", "Studies that never settled or are below the expected number of images.",
                    all.size(), all.isEmpty() ? Severity.NORMAL : Severity.CRITICAL, "/upcoming?state=PROBLEM",
                    all.stream().limit(SAMPLE).map(s -> new Row(
                            s.getPatientName() == null ? "(no name)" : s.getPatientName().replace("^", ", "),
                            s.getInstanceCount() == null ? "count not reported" : s.getInstanceCount() + " images",
                            Target.STUDY, s.getId())).toList());
        }
    }

    @Component
    @Order(35)
    static class ProtocolFailures implements Provider {
        private final com.bms.processing.service.protocol.ProtocolValidationService validation;

        ProtocolFailures(com.bms.processing.service.protocol.ProtocolValidationService validation) {
            this.validation = validation;
        }

        @Override
        public String key() {
            return "protocol-failures";
        }

        @Override
        public Snapshot snapshot() {
            List<com.bms.processing.service.protocol.ProtocolValidationService.View> failed = validation.failures();

            return new Snapshot(key(), "Studies that failed their protocol check",
                    "Required series were not found (detected by name patterns). Accepted studies are not listed.",
                    failed.size(), failed.isEmpty() ? Severity.NORMAL : Severity.ATTENTION, "/upcoming?state=PROBLEM",
                    failed.stream().limit(SAMPLE).map(v -> new Row(
                            "Rule: " + v.validation().getRuleName(),
                            v.validation().getSeriesCount() + " series reported",
                            Target.STUDY, v.validation().getStudyId())).toList());
        }
    }

    // ------------------------------------------------------------------ tasks

    @Component
    @Order(40)
    static class MyTasks implements Provider {
        private final TaskService tasks;

        MyTasks(TaskService tasks) {
            this.tasks = tasks;
        }

        @Override
        public String key() {
            return "my-tasks";
        }

        @Override
        public Snapshot snapshot() {
            List<CaseTaskEntity> mine = tasks.mine();

            return new Snapshot(key(), "My tasks", "Open tasks assigned to you.", mine.size(), Severity.NORMAL, "/tasks?scope=mine",
                    mine.stream().limit(SAMPLE).map(t -> new Row(t.getTitle(),
                            t.getDueAt() == null ? t.getPriority().name() : t.getPriority() + " - due " + t.getDueAt(),
                            Target.TASK, t.getId())).toList());
        }
    }

    @Component
    @Order(50)
    static class OverdueTasks implements Provider {
        private final TaskService tasks;

        OverdueTasks(TaskService tasks) {
            this.tasks = tasks;
        }

        @Override
        public String key() {
            return "overdue-tasks";
        }

        @Override
        public Snapshot snapshot() {
            List<CaseTaskEntity> overdue = tasks.search(new TaskFilter(null, false, null, null, null, null, null, true, null, null));

            return new Snapshot(key(), "Overdue tasks", "Active tasks past their due time, for everyone.", overdue.size(),
                    overdue.isEmpty() ? Severity.NORMAL : Severity.CRITICAL, "/tasks?scope=overdue",
                    overdue.stream().limit(SAMPLE).map(t -> new Row(t.getTitle(),
                            (t.getAssigneeName() == null ? "unassigned" : t.getAssigneeName()) + " - due " + t.getDueAt(),
                            Target.TASK, t.getId())).toList());
        }
    }

    // ------------------------------------------------------------------ SLA, vendors, issues

    @Component
    @Order(60)
    static class SlaAtRisk implements Provider {
        private final SlaDashboardService sla;

        SlaAtRisk(SlaDashboardService sla) {
            this.sla = sla;
        }

        @Override
        public String key() {
            return "sla-at-risk";
        }

        @Override
        public Snapshot snapshot() {
            var dashboard = sla.build(DashboardFilter.all());
            List<InFlightItem> risk = new java.util.ArrayList<>(dashboard.overdue());
            risk.addAll(dashboard.approaching());

            return new Snapshot(key(), "Cases past or approaching their SLA",
                    dashboard.overdue().size() + " overdue, " + dashboard.approaching().size() + " approaching a deadline.",
                    risk.size(), dashboard.overdue().isEmpty() ? (risk.isEmpty() ? Severity.NORMAL : Severity.ATTENTION) : Severity.CRITICAL,
                    "/processing",
                    risk.stream().limit(SAMPLE).map(i -> new Row(caseLabel(i.record()),
                            i.stage() + (i.vendor() == null ? "" : " " + i.vendor()) + " - " + i.evaluation().state()
                                    + " (" + i.evaluation().percentUsed() + "% of target)",
                            Target.CASE, i.record().getId())).toList());
        }
    }

    /**
     * 10162026 Phase 2.1: cases past their case turnaround (acquired to processed, 30 operating hours). This is the ACTIONABLE
     * overdue list: time spent blocked by an issue does not count, and a case that is blocked right now is not listed.
     */
    @Component
    @Order(25)
    static class OverdueProcessing implements Provider {
        private static final java.time.format.DateTimeFormatter WHEN =
                java.time.format.DateTimeFormatter.ofPattern("MMM d, h:mm a", java.util.Locale.ENGLISH)
                        .withZone(com.bms.processing.service.sla.PrismBusinessCalendar.ZONE);

        private final CaseRecordService cases;
        private final com.bms.processing.service.sla.CaseTurnaroundService turnaround;
        private final java.time.Clock clock;

        OverdueProcessing(CaseRecordService cases, com.bms.processing.service.sla.CaseTurnaroundService turnaround, java.time.Clock clock) {
            this.cases = cases;
            this.turnaround = turnaround;
            this.clock = clock;
        }

        @Override
        public String key() {
            return "overdue-processing";
        }

        @Override
        public Snapshot snapshot() {
            List<CaseRecordEntity> inProcessing = cases.findAll().stream()
                    .filter(c -> c.getPatientStatus() == PatientStatus.ACQUIRED || c.getPatientStatus() == PatientStatus.PROCESSING)
                    .toList();
            var results = turnaround.forCases(inProcessing);

            List<CaseRecordEntity> overdue = inProcessing.stream()
                    .filter(c -> results.get(c.getId()) != null && results.get(c.getId()).overdue())
                    .sorted(java.util.Comparator.comparing((CaseRecordEntity c) -> results.get(c.getId()).deadline()))
                    .toList();

            java.time.Instant now = clock.instant();

            return new Snapshot(key(), "Overdue processing cases",
                    "Cases acquired more than three business days of operating time ago and not yet processed. Time spent blocked by an issue "
                            + "is not counted, and a blocked case is not listed.",
                    overdue.size(), overdue.isEmpty() ? Severity.NORMAL : Severity.CRITICAL, "/processing",
                    overdue.stream().limit(SAMPLE).map(c -> {
                        var r = results.get(c.getId());
                        long hoursOver = com.bms.processing.service.sla.PrismBusinessCalendar.between(r.deadline(), now).toHours();

                        return new Row(caseLabel(c), "Due " + WHEN.format(r.deadline()) + ", " + hoursOver + " operating hour"
                                + (hoursOver == 1 ? "" : "s") + " over", Target.CASE, c.getId());
                    }).toList());
        }
    }

    @Component
    @Order(70)
    static class ThirdPartyFailures implements Provider {
        private final CaseRecordService cases;

        ThirdPartyFailures(CaseRecordService cases) {
            this.cases = cases;
        }

        @Override
        public String key() {
            return "vendor-failures";
        }

        @Override
        public Snapshot snapshot() {
            List<CaseRecordEntity> failed = cases.findAll().stream()
                    .filter(c -> c.getPatientStatus() != PatientStatus.COMPLETED && c.getPatientStatus() != PatientStatus.CANCELLED)
                    .filter(c -> c.getImekaStatus() == ThirdPartyStatus.ERROR || c.getDuramapStatus() == ThirdPartyStatus.ERROR
                            || c.getNeuroreaderStatus() == ThirdPartyStatus.ERROR)
                    .toList();

            return new Snapshot(key(), "Third-party processing failures", "Open cases where IMEKA, DuraMap or Neuroreader reported an error.",
                    failed.size(), failed.isEmpty() ? Severity.NORMAL : Severity.CRITICAL, "/errors",
                    failed.stream().limit(SAMPLE).map(c -> new Row(caseLabel(c),
                            (c.getImekaStatus() == ThirdPartyStatus.ERROR ? "IMEKA " : "")
                                    + (c.getDuramapStatus() == ThirdPartyStatus.ERROR ? "DuraMap " : "")
                                    + (c.getNeuroreaderStatus() == ThirdPartyStatus.ERROR ? "Neuroreader" : ""),
                            Target.CASE, c.getId())).toList());
        }
    }

    @Component
    @Order(80)
    static class BlockingIssues implements Provider {
        private final CaseIssueService issues;

        BlockingIssues(CaseIssueService issues) {
            this.issues = issues;
        }

        @Override
        public String key() {
            return "blocking-issues";
        }

        @Override
        public Snapshot snapshot() {
            // 10162026 findAll() left the case lazy, so reading it here threw LazyInitializationException and the queue was
            // silently dropped from the Overview. This query loads the case with the issue.
            List<CaseIssueEntity> blocking = issues.findByStatusWithCaseRecord(CaseIssueStatus.ACTIVE).stream()
                    .filter(i -> i.getStatus() == CaseIssueStatus.ACTIVE && Boolean.TRUE.equals(i.getBlocking()))
                    .filter(i -> !i.getCaseRecord().isPendingDeletion())
                    .toList();

            return new Snapshot(key(), "Blocking case issues", "Active issues that stop a case from being completed.",
                    blocking.size(), blocking.isEmpty() ? Severity.NORMAL : Severity.ATTENTION, "/errors",
                    blocking.stream().limit(SAMPLE).map(i -> new Row(caseLabel(i.getCaseRecord()), i.getTitle(), Target.CASE,
                            i.getCaseRecord().getId())).toList());
        }
    }
}
