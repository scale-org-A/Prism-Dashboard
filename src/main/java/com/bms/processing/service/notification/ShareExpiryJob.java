package com.bms.processing.service.notification;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.service.JobRunRecorder;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Tells the person who created a secure share when it is about to expire (default: within two days), once per share.
 * Revoked and already expired shares are ignored.
 */
@Component
public class ShareExpiryJob {

    public static final String JOB_NAME = "share-expiry";

    private final CaseSecureShareRepository shares;
    private final AppUserRepository users;
    private final NotificationPublisher publisher;
    private final JobRunRecorder recorder;
    private final Clock clock;
    private final Duration warnBefore;

    public ShareExpiryJob(
            CaseSecureShareRepository shares,
            AppUserRepository users,
            NotificationPublisher publisher,
            JobRunRecorder recorder,
            Clock clock,
            @Value("${prism.notifications.share-expiry-warning-hours:48}") long warnHours
    ) {
        this.shares = shares;
        this.users = users;
        this.publisher = publisher;
        this.recorder = recorder;
        this.clock = clock;
        this.warnBefore = Duration.ofHours(Math.max(1, warnHours));
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofHours(1));
    }

    @Scheduled(fixedDelay = 3600, initialDelay = 300, timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> runOnce() + " expiry notifications");
    }

    public int runOnce() {
        ZoneId zone = clock.getZone();
        LocalDateTime now = LocalDateTime.now(clock);
        int created = 0;

        for (CaseSecureShareEntity share : shares.findByRevokedAtIsNullAndExpiresAtBetween(now, now.plus(warnBefore))) {
            Set<String> creator = users.findAll().stream()
                    .filter(u -> share.getCreatedBy() != null && share.getCreatedBy().equalsIgnoreCase(u.getUsername()))
                    .map(AppUserEntity::getSubject)
                    .collect(java.util.stream.Collectors.toSet());

            if (creator.isEmpty()) {
                continue;
            }

            var result = publisher.publish(NotificationRequest.of(NotificationCategory.SECURE_SHARE_EXPIRING,
                            "SHAREEXP:" + share.getId() + ":" + share.getExpiresAt().atZone(zone).toEpochSecond())
                    .withText("A secure share is about to expire", "A share you created expires soon. Open the case files to extend or recreate it.")
                    .withCase(share.getCaseRecord().getId(), null, null)
                    .withRecipients(creator));

            if (result.isPresent()) {
                created++;
            }
        }

        return created;
    }
}
