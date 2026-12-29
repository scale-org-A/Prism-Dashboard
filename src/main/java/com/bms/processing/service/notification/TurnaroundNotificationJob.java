package com.bms.processing.service.notification;

import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.notification.lifecycle.NotificationReconciler;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import com.bms.processing.service.sla.CaseTurnaroundService;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * Raises one notification for every case whose processing turnaround (30 operating hours from acquisition to processed,
 * not counting time blocked by an active blocking issue) has been exceeded. Only cases the rules call overdue are reported,
 * so a case that is blocked right now, or whose clock cannot be judged, is never reported.
 *
 * The dedupe key holds the case and its deadline: one notice per overdue case, and a new one only if the case starts a new
 * turnaround (a new deadline) later. This is separate from the SLA policy notifications, which measure stages against
 * configurable targets. The text is generic.
 */
@Component
public class TurnaroundNotificationJob {

    public static final String JOB_NAME = "turnaround-notifications";

    private final CaseRecordRepository cases;
    private final CaseTurnaroundService turnaround;
    private final NotificationPublisher publisher;
    private final CaseAssignmentRepository assignments;
    private final JobRunRecorder recorder;
    private final NotificationReconciler reconciler;
    private final long intervalSeconds;

    public TurnaroundNotificationJob(
            CaseRecordRepository cases,
            CaseTurnaroundService turnaround,
            NotificationPublisher publisher,
            CaseAssignmentRepository assignments,
            JobRunRecorder recorder,
            NotificationReconciler reconciler,
            @Value("${prism.notifications.turnaround-check-seconds:600}") long intervalSeconds
    ) {
        this.cases = cases;
        this.turnaround = turnaround;
        this.publisher = publisher;
        this.assignments = assignments;
        this.recorder = recorder;
        this.reconciler = reconciler;
        this.intervalSeconds = Math.max(60, intervalSeconds);
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.notifications.turnaround-check-seconds:600}", initialDelayString = "150", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> runOnce() + " new turnaround notifications");
    }

    /** @return how many new notifications were created */
    public int runOnce() {
        List<CaseRecordEntity> inProcessing = cases.findByDeletionStatusOrderByIdDesc(CaseRecordEntity.DELETION_ACTIVE).stream()
                .filter(c -> c.getPatientStatus() == PatientStatus.ACQUIRED || c.getPatientStatus() == PatientStatus.PROCESSING)
                .toList();

        if (inProcessing.isEmpty()) {
            return 0;
        }

        Map<Long, Result> results = SystemSecurity.run(() -> turnaround.forCases(inProcessing));
        int created = 0;

        for (CaseRecordEntity c : inProcessing) {
            Result result = results.get(c.getId());

            if (result == null || !result.overdue() || result.deadline() == null) {
                continue;
            }

            String owner = assignments.findByCaseRecordId(c.getId()).map(CaseAssignmentEntity::getOwnerUserId).orElse(null);

            var published = publisher.publishCycle(NotificationRequest.of(NotificationCategory.TURNAROUND_EXCEEDED,
                            "TURNAROUND:" + c.getId() + ":" + result.deadline().getEpochSecond())
                    .withText("A case has exceeded its processing turnaround",
                            "A case has used up its processing time. Open Processing to see the overdue cases.")
                    .withCase(c.getId(), c.getSiteName(), owner)
                    .withAttribute(NotificationRequest.DEADLINE, String.valueOf(result.deadline().getEpochSecond())));

            if (published.isPresent()) {
                created++;

                // 10182026: a case may have left processing while this run was deciding; confirm the new alert against the real state
                reconciler.reconcileCase(c.getId());
            }
        }

        return created;
    }
}
