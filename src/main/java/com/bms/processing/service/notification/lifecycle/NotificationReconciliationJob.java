package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.lifecycle.NotificationReconciler.Summary;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.concurrent.TimeUnit;

/**
 * Runs the {@link NotificationReconciler} over every active notification on a schedule. This is what resolves the alerts that
 * existed before notification lifecycle did (the first run after an upgrade), and what repairs any event that was missed.
 *
 * Safe to run at any time and as often as wanted: it resolves only notifications whose condition no longer applies, deletes
 * nothing, sends no email and leaves every other notification alone. Each run logs how many notifications it examined and how
 * many it resolved (counts only, no notification content). Set {@code prism.notifications.reconcile-enabled=false} to switch
 * the scheduled run off.
 */
@Component
public class NotificationReconciliationJob {

    public static final String JOB_NAME = "notification-reconciliation";
    private static final Logger log = LoggerFactory.getLogger(NotificationReconciliationJob.class);

    private final NotificationReconciler reconciler;
    private final JobRunRecorder recorder;
    private final boolean enabled;
    private final long intervalSeconds;

    public NotificationReconciliationJob(
            NotificationReconciler reconciler,
            JobRunRecorder recorder,
            @Value("${prism.notifications.reconcile-enabled:true}") boolean enabled,
            @Value("${prism.notifications.reconcile-seconds:600}") long intervalSeconds
    ) {
        this.reconciler = reconciler;
        this.recorder = recorder;
        this.enabled = enabled;
        this.intervalSeconds = Math.max(60, intervalSeconds);
    }

    @PostConstruct
    void register() {
        if (enabled) {
            recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
        }
    }

    @Scheduled(fixedDelayString = "${prism.notifications.reconcile-seconds:600}", initialDelayString = "45", timeUnit = TimeUnit.SECONDS)
    public void run() {
        if (!enabled) {
            return;
        }

        recorder.run(JOB_NAME, () -> {
            Summary summary = runOnce();

            return summary.examined() + " examined, " + summary.resolved() + " resolved";
        });
    }

    /** @return how many active notifications were examined and how many were resolved */
    public Summary runOnce() {
        Summary summary = reconciler.reconcileAll();

        log.info("Notification reconciliation: {} active notifications examined, {} resolved", summary.examined(), summary.resolved());

        return summary;
    }
}
