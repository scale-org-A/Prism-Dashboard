package com.bms.processing.service.notification;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.service.EmailService;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.OutboxStore.Claimed;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Sends the emails waiting in the outbox. Runs on a schedule and can be called directly (tests, the "send now" button).
 *
 * Failure model: an email that cannot be sent stays in the outbox and is retried with growing delays; after the maximum
 * number of attempts it is marked FAILED, an administrator-facing notification is published once, and the row stays
 * visible until someone retries or discards it. A crash between claiming and sending releases the row again after
 * ten minutes, so an email can be sent twice in that rare case but is never lost.
 */
@Component
public class OutboxDispatcher {

    public static final String JOB_NAME = "email-outbox";
    private static final Logger log = LoggerFactory.getLogger(OutboxDispatcher.class);

    public record Result(int sent, int retrying, int failed) {
    }

    private final OutboxStore store;
    private final EmailService emailService;
    private final NotificationPublisher publisher;
    private final JobRunRecorder recorder;
    private final int maxAttempts;
    private final int batchSize;
    private final long intervalSeconds;

    public OutboxDispatcher(
            OutboxStore store,
            EmailService emailService,
            NotificationPublisher publisher,
            JobRunRecorder recorder,
            @Value("${prism.notifications.outbox.max-attempts:8}") int maxAttempts,
            @Value("${prism.notifications.outbox.batch-size:20}") int batchSize,
            @Value("${prism.notifications.outbox.interval-seconds:30}") long intervalSeconds
    ) {
        this.store = store;
        this.emailService = emailService;
        this.publisher = publisher;
        this.recorder = recorder;
        this.maxAttempts = Math.max(1, maxAttempts);
        this.batchSize = Math.max(1, batchSize);
        this.intervalSeconds = Math.max(5, intervalSeconds);
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.notifications.outbox.interval-seconds:30}", initialDelayString = "20", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> {
            Result r = runOnce();

            if (r.failed() > 0) {
                throw new JobRunRecorder.JobFailure(r.sent() + " sent, " + r.retrying() + " will retry, " + r.failed() + " gave up");
            }

            return r.sent() + " sent, " + r.retrying() + " will retry";
        });
    }

    public Result runOnce() {
        store.releaseStuck(Duration.ofMinutes(10));

        List<Claimed> claimed = store.claim(batchSize);
        int sent = 0;
        int retrying = 0;
        int failed = 0;

        for (Claimed mail : claimed) {
            try {
                emailService.sendEmail(mail.to(), mail.cc(), mail.subject(), mail.body());
                store.markSent(mail.id());
                sent++;
            } catch (Exception ex) {
                boolean terminal = store.markFailed(mail.id(), ex.getClass().getName(), maxAttempts);
                log.warn("Outbox email {} attempt {} failed: {}", mail.id(), mail.attempt(), ex.getClass().getSimpleName());

                if (terminal) {
                    failed++;
                    reportFailure(mail);
                } else {
                    retrying++;
                }
            }
        }

        return new Result(sent, retrying, failed);
    }

    private void reportFailure(Claimed mail) {
        try {
            publisher.publish(NotificationRequest.of(NotificationCategory.EMAIL_DELIVERY_FAILED,
                            "outbox-failed:" + mail.id())
                    .withText("An email could not be delivered",
                            "An email was not delivered after " + maxAttempts + " attempts. Open Alerts under Administration, then Delivery, to retry or discard it."));
        } catch (RuntimeException ex) {
            log.warn("Could not report an email delivery failure: {}", ex.getClass().getSimpleName());
        }
    }
}
