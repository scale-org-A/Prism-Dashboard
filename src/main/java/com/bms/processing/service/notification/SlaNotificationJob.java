package com.bms.processing.service.notification;

import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.notification.lifecycle.NotificationReconciler;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.sla.SlaDashboardService.Dashboard;
import com.bms.processing.service.sla.SlaDashboardService.DashboardFilter;
import com.bms.processing.service.sla.SlaDashboardService.InFlightItem;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Raises one notification for every open case that has exceeded an SLA target. The same overdue stage is reported once:
 * the dedupe key contains the case, stage, vendor, policy and the deadline, so it changes only when the case enters the
 * stage again. Cases whose stage entry time is unknown are never reported (the dashboard does not judge them).
 */
@Component
public class SlaNotificationJob {

    public static final String JOB_NAME = "sla-notifications";

    private final SlaDashboardService dashboard;
    private final NotificationPublisher publisher;
    private final CaseAssignmentRepository assignments;
    private final JobRunRecorder recorder;
    private final NotificationReconciler reconciler;
    private final long intervalSeconds;

    public SlaNotificationJob(
            SlaDashboardService dashboard,
            NotificationPublisher publisher,
            CaseAssignmentRepository assignments,
            JobRunRecorder recorder,
            NotificationReconciler reconciler,
            @Value("${prism.notifications.sla-check-seconds:600}") long intervalSeconds
    ) {
        this.dashboard = dashboard;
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

    @Scheduled(fixedDelayString = "${prism.notifications.sla-check-seconds:600}", initialDelayString = "120", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> {
            int published = runOnce();

            return published + " new SLA notifications";
        });
    }

    /** The identity of one overdue stage: the same key is used to judge later whether the alert still applies. */
    public static String keyOf(InFlightItem item) {
        long deadline = item.evaluation().deadline() == null ? 0 : item.evaluation().deadline().getEpochSecond();

        return "SLA:" + item.record().getId() + ":" + item.stage() + ":" + (item.vendor() == null ? "-" : item.vendor())
                + ":" + item.policy().getId() + ":" + deadline;
    }

    /** @return how many new notifications were created */
    public int runOnce() {
        Dashboard d = SystemSecurity.run(() -> dashboard.build(DashboardFilter.all()));
        int created = 0;

        for (InFlightItem item : d.overdue()) {
            Long caseId = item.record().getId();
            String owner = assignments.findByCaseRecordId(caseId).map(CaseAssignmentEntity::getOwnerUserId).orElse(null);
            String key = keyOf(item);

            var result = publisher.publishCycle(NotificationRequest.of(NotificationCategory.SLA_EXCEEDED, key)
                    .withText("A case has exceeded its SLA target", "A case passed the target of an SLA policy. Open Overview to see it.")
                    .withCase(caseId, item.record().getSiteName(), owner));

            if (result.isPresent()) {
                created++;
                reconciler.reconcileCase(caseId); // 10182026: confirm the new alert against the real state
            }
        }

        return created;
    }
}
