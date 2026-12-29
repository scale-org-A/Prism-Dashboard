package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.lifecycle.NotificationReconciler;
import com.bms.processing.service.sla.CaseTurnaround.Phase;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import com.bms.processing.service.sla.CaseTurnaroundService;
import com.bms.processing.service.sla.PrismBusinessCalendar;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Warns before a case runs out of its 30 operating hours. A rule on "Processing deadline approaching" says how early (for
 * example 6 hours before); this job looks at the cases in processing and, for each warning time some enabled rule uses, publishes one
 * notification per case and deadline once the remaining actionable time is at or below it. It does nothing when no such rule is on.
 *
 * Only a case whose clock is running is warned about: a case paused by a blocking issue, one already overdue (the exceeded notice
 * covers it) and one whose clock cannot be judged are skipped. The warning ends by itself when the case leaves processing, becomes
 * overdue or gets a new deadline (see the notification lifecycle). The key holds the case, the deadline and the warning time, so
 * repeating the run, running two instances or restarting announces nothing twice.
 */
@Component
public class TurnaroundApproachingJob {

    public static final String JOB_NAME = "turnaround-approaching";

    private final NotificationRuleRepository rules;
    private final CaseRecordRepository cases;
    private final CaseTurnaroundService turnaround;
    private final NotificationPublisher publisher;
    private final CaseAssignmentRepository assignments;
    private final NotificationReconciler reconciler;
    private final JobRunRecorder recorder;
    private final long intervalSeconds;

    public TurnaroundApproachingJob(
            NotificationRuleRepository rules,
            CaseRecordRepository cases,
            CaseTurnaroundService turnaround,
            NotificationPublisher publisher,
            CaseAssignmentRepository assignments,
            NotificationReconciler reconciler,
            JobRunRecorder recorder,
            @Value("${prism.notifications.turnaround-approaching-seconds:600}") long intervalSeconds
    ) {
        this.rules = rules;
        this.cases = cases;
        this.turnaround = turnaround;
        this.publisher = publisher;
        this.assignments = assignments;
        this.reconciler = reconciler;
        this.recorder = recorder;
        this.intervalSeconds = Math.max(60, intervalSeconds);
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.notifications.turnaround-approaching-seconds:600}", initialDelayString = "180", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> runOnce() + " new approaching-deadline notifications");
    }

    /** @return how many new notifications were created */
    public int runOnce() {
        Set<Integer> thresholds = rules.findByTriggerAndEnabledTrueOrderByIdAsc(NotificationTrigger.SLA_APPROACHING).stream()
                .map(NotificationRuleEntity::getApproachingHours).filter(java.util.Objects::nonNull).collect(Collectors.toCollection(TreeSet::new));

        if (thresholds.isEmpty()) {
            return 0;
        }

        List<CaseRecordEntity> inProcessing = cases.findByDeletionStatusOrderByIdDesc(CaseRecordEntity.DELETION_ACTIVE).stream()
                .filter(c -> c.getPatientStatus() == PatientStatus.ACQUIRED || c.getPatientStatus() == PatientStatus.PROCESSING).toList();

        if (inProcessing.isEmpty()) {
            return 0;
        }

        Map<Long, Result> results = SystemSecurity.run(() -> turnaround.forCases(inProcessing));
        int created = 0;

        for (CaseRecordEntity c : inProcessing) {
            Result r = results.get(c.getId());

            if (r == null || r.phase() != Phase.RUNNING || r.overdue() || r.blockedNow() || r.deadline() == null) {
                continue;
            }

            Duration remaining = PrismBusinessCalendar.CASE_TURNAROUND.minus(r.actionable());
            String owner = assignments.findByCaseRecordId(c.getId()).map(CaseAssignmentEntity::getOwnerUserId).orElse(null);

            for (int hours : thresholds) {
                if (remaining.compareTo(Duration.ofHours(hours)) > 0) {
                    continue;
                }

                var published = publisher.publishCycle(NotificationRequest.of(NotificationCategory.TURNAROUND_APPROACHING,
                                "TURNAROUNDNEAR:" + c.getId() + ":" + r.deadline().getEpochSecond() + ":" + hours)
                        .withText("A case is close to its processing deadline", "A case in processing is close to its turnaround deadline. Open Processing to see it.")
                        .withCase(c.getId(), c.getSiteName(), owner)
                        .withAttribute(NotificationRequest.THRESHOLD_HOURS, String.valueOf(hours))
                        .withAttribute(NotificationRequest.DEADLINE, String.valueOf(r.deadline().getEpochSecond())));

                if (published.isPresent()) {
                    created++;
                    reconciler.reconcileCase(c.getId());
                }
            }
        }

        return created;
    }
}
