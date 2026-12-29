package com.bms.processing.service.notification;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.EscalationRuleEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationEscalationEntity;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.EscalationChannel;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.EscalationRuleRepository;
import com.bms.processing.repository.NotificationEscalationRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Applies escalation rules: when a notification has been waiting for acknowledgement longer than a rule allows, the
 * people named by the rule are told as well. An escalation is its own record, fires at most once per (notification,
 * rule), never rewrites the original, and stops as soon as anyone acknowledges the notification.
 *
 * Only notifications from the last seven days are considered, so a rule created later does not flood people with old items.
 */
@Component
public class EscalationService {

    public static final String JOB_NAME = "notification-escalation";
    static final Duration LOOKBACK = Duration.ofDays(7);
    private static final Logger log = LoggerFactory.getLogger(EscalationService.class);

    private final EscalationRuleRepository rules;
    private final NotificationRepository notifications;
    private final UserNotificationRepository userNotifications;
    private final NotificationEscalationRepository escalations;
    private final AppUserRepository users;
    private final CaseAssignmentRepository assignments;
    private final NotificationPublisher publisher;
    private final TransactionTemplate transaction;
    private final JobRunRecorder recorder;
    private final Clock clock;

    public EscalationService(
            EscalationRuleRepository rules,
            NotificationRepository notifications,
            UserNotificationRepository userNotifications,
            NotificationEscalationRepository escalations,
            AppUserRepository users,
            CaseAssignmentRepository assignments,
            NotificationPublisher publisher,
            org.springframework.transaction.PlatformTransactionManager transactionManager,
            JobRunRecorder recorder,
            Clock clock
    ) {
        this.rules = rules;
        this.notifications = notifications;
        this.userNotifications = userNotifications;
        this.escalations = escalations;
        this.users = users;
        this.assignments = assignments;
        this.publisher = publisher;
        this.transaction = new TransactionTemplate(transactionManager);
        this.recorder = recorder;
        this.clock = clock;
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofMinutes(2));
    }

    @Scheduled(fixedDelay = 60, initialDelay = 90, timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> runOnce() + " escalations");
    }

    /** @return how many escalations were performed */
    public int runOnce() {
        Instant now = clock.instant();
        int done = 0;

        for (EscalationRuleEntity rule : rules.findByEnabledTrue()) {
            Instant cutoff = now.minus(Duration.ofMinutes(rule.getAfterMinutes()));

            for (NotificationEntity n : notifications.findByCategoryAndCreatedAtBetween(rule.getCategory(), now.minus(LOOKBACK), cutoff)) {
                if (n.isResolved() || !n.getSeverity().atLeast(rule.getMinSeverity())) {
                    continue; // a resolved notification is history: nobody is escalated to about a condition that has ended
                }

                try {
                    if (Boolean.TRUE.equals(transaction.execute(status -> escalate(rule, n, now)))) {
                        done++;
                    }
                } catch (DataIntegrityViolationException ex) {
                    // another instance escalated it at the same moment: the unique constraint did its job
                    log.debug("Escalation already recorded");
                } catch (RuntimeException ex) {
                    log.warn("Escalation failed: {}", ex.getClass().getSimpleName());
                }
            }
        }

        return done;
    }

    private boolean escalate(EscalationRuleEntity rule, NotificationEntity n, Instant now) {
        // re-read inside the transaction: the condition may have ended since the list was loaded
        if (notifications.findById(n.getId()).map(NotificationEntity::isResolved).orElse(true)) {
            return false;
        }

        if (escalations.existsByNotificationIdAndRuleId(n.getId(), rule.getId())) {
            return false;
        }

        List<UserNotificationEntity> recipients = userNotifications.findByNotificationId(n.getId());

        if (recipients.isEmpty() || recipients.stream().anyMatch(r -> r.getAcknowledgedAt() != null)) {
            return false; // nobody was told, or someone has already taken it
        }

        List<AppUserEntity> everyone = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
        Set<String> targets = new LinkedHashSet<>();
        NotificationRequest context = NotificationRequest.of(n.getCategory(), n.getSeverity(), n.getDedupeKey())
                .withCase(n.getCaseRecordId(), n.getSiteName(),
                        n.getCaseRecordId() == null ? null
                                : assignments.findByCaseRecordId(n.getCaseRecordId()).map(a -> a.getOwnerUserId()).orElse(null));

        RecipientResolver.addTarget(targets, rule.getTargetType(), rule.getTargetValue(), context, everyone);

        for (UserNotificationEntity r : recipients) {
            targets.remove(r.getRecipientUserId()); // already told
        }

        NotificationEscalationEntity record = new NotificationEscalationEntity();
        record.setNotificationId(n.getId());
        record.setRuleId(rule.getId());
        record.setEscalatedAt(now);
        record.setRecipientCount(0);
        record = escalations.saveAndFlush(record);

        int added = publisher.addRecipients(n, targets, record.getId(),
                rule.getChannel() != EscalationChannel.EMAIL, rule.getChannel() != EscalationChannel.IN_APP);

        record.setRecipientCount(added);
        escalations.save(record);

        return true;
    }
}
