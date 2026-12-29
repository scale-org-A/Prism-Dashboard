package com.bms.processing.service.notification;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationPreferenceEntity;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationPreferenceRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRouteRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.notification.automation.AutomationRuleEngine;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Creates a notification and delivers it: one row per recipient for the in-app bell and the Notifications page, an outbox
 * email for recipients who asked for email, and a push signal to open sessions once everything is committed.
 *
 * Idempotent: a request whose dedupeKey already exists does nothing. Internal component (called by event listeners and
 * jobs, which have no user context); it only ever stores generic text.
 *
 * Preferences: a person's defaults are in-app on, email off. Turning in-app off removes the entry for them, except
 * for CRITICAL notifications, which always appear. Email is never used for EMAIL_DELIVERY_FAILED (it would loop).
 */
@Component
public class NotificationPublisher {

    private final NotificationRepository notifications;
    private final UserNotificationRepository userNotifications;
    private final NotificationRouteRepository routes;
    private final NotificationPreferenceRepository preferences;
    private final AppUserRepository users;
    private final EmailOutboxService outbox;
    private final NotificationBroadcaster broadcaster;
    private final Clock clock;
    private final TransactionTemplate transaction;
    private final String baseUrl;
    private final ObjectProvider<AutomationRuleEngine> rules;

    public NotificationPublisher(
            NotificationRepository notifications,
            UserNotificationRepository userNotifications,
            NotificationRouteRepository routes,
            NotificationPreferenceRepository preferences,
            AppUserRepository users,
            EmailOutboxService outbox,
            NotificationBroadcaster broadcaster,
            Clock clock,
            PlatformTransactionManager transactionManager,
            @Value("${prism.external-base-url:http://localhost:8081}") String baseUrl,
            ObjectProvider<AutomationRuleEngine> rules
    ) {
        this.rules = rules;
        this.transaction = new TransactionTemplate(transactionManager);
        this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.notifications = notifications;
        this.userNotifications = userNotifications;
        this.routes = routes;
        this.preferences = preferences;
        this.users = users;
        this.outbox = outbox;
        this.broadcaster = broadcaster;
        this.clock = clock;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /**
     * @return the id of the new notification, or empty when it was a duplicate or nobody is to be told
     *
     * Runs in its own transaction. Two publishers racing on the same key both pass the existence check; the database's
     * unique key lets one insert win and the loser's transaction is aborted. That loser is a duplicate, not an error, so
     * the violation is caught here, outside the aborted transaction.
     */
    public Optional<Long> publish(NotificationRequest request) {
        try {
            return transaction.execute(status -> create(request));
        } catch (DataIntegrityViolationException ex) {
            if (request.dedupeKey() != null) {
                return Optional.empty();
            }

            throw ex;
        }
    }

    /**
     * Publishes the notification for a CONDITION that can end and later begin again (a case past its turnaround, an overdue
     * stage). While the condition has an active notification nothing new is created; once those are resolved a new occurrence
     * gets a new notification of its own ("key", then "key:1", "key:2" ...) and the earlier ones stay as history, never reopened.
     * Two publishers racing for the same occurrence both pick the same key, and the unique key lets one win.
     */
    public Optional<Long> publishCycle(NotificationRequest request) {
        List<NotificationEntity> history = notifications.findOfCondition(request.dedupeKey());

        if (history.stream().anyMatch(n -> n.getState() == com.bms.processing.model.NotificationLifecycle.ACTIVE)) {
            return Optional.empty();
        }

        return publish(history.isEmpty() ? request : request.withDedupeKey(request.dedupeKey() + ":" + history.size()));
    }

    private Optional<Long> create(NotificationRequest request) {
        if (request.dedupeKey() != null && notifications.existsByDedupeKey(request.dedupeKey())) {
            return Optional.empty();
        }

        List<AppUserEntity> everyone = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
        Set<String> recipients = new java.util.LinkedHashSet<>(RecipientResolver.resolve(request, routes.findByCategory(request.category()), everyone));

        // 10182026: the administrators' automation rules add people and emails to this same notification (one event, one notification)
        AutomationRuleEngine engine = rules.getIfAvailable();
        AutomationRuleEngine.Plan plan = engine == null ? AutomationRuleEngine.Plan.NONE : engine.plan(request, everyone);
        recipients.addAll(plan.inAppSubjects());

        // a rule that matched but could reach nobody still leaves a record, so its history can say so
        if (recipients.isEmpty() && plan.isEmpty()) {
            return Optional.empty();
        }

        NotificationEntity n = new NotificationEntity();
        n.setCategory(request.category());
        n.setSeverity(request.severity());
        n.setTitle(truncate(request.title() == null || request.title().isBlank() ? request.category().label() : request.title(), 200));
        n.setBody(request.body());

        // 10202026 the words an automation rule wrote for the in-app notification replace the event's generic text, for this notification
        // only: it is stored with them, so editing the rule or its template later never changes what was already delivered
        if (plan.inAppText() != null) {
            if (plan.inAppText().title() != null) {
                n.setTitle(truncate(plan.inAppText().title(), 200));
            }

            if (plan.inAppText().message() != null) {
                n.setBody(plan.inAppText().message());
            }
        }

        n.setCaseRecordId(request.caseId());
        n.setTaskId(request.taskId());
        n.setStudyId(request.studyId());
        n.setSiteName(request.siteName());
        n.setDedupeKey(request.dedupeKey());
        n.setCreatedAt(clock.instant());
        n = notifications.saveAndFlush(n);

        Map<String, NotificationPreferenceEntity> prefs = preferences.findByCategoryAndUserIdIn(request.category(), recipients).stream()
                .collect(Collectors.toMap(NotificationPreferenceEntity::getUserId, p -> p));
        Map<String, AppUserEntity> byId = everyone.stream().collect(Collectors.toMap(AppUserEntity::getSubject, u -> u, (a, b) -> a));

        List<String> notified = new ArrayList<>();

        for (String userId : recipients) {
            NotificationPreferenceEntity pref = prefs.get(userId);
            boolean inApp = pref == null || pref.isInApp() || request.severity() == NotificationSeverity.CRITICAL;
            // a rule that already emails this person about this event replaces the generic preference email, so they get one, not two
            boolean email = pref != null && pref.isEmail() && request.category() != NotificationCategory.EMAIL_DELIVERY_FAILED
                    && !plan.emailedSubjects().contains(userId);

            if (inApp) {
                UserNotificationEntity row = new UserNotificationEntity();
                row.setNotificationId(n.getId());
                row.setRecipientUserId(userId);
                row.setDeliveredAt(clock.instant());
                userNotifications.save(row);
                notified.add(userId);
            }

            AppUserEntity user = byId.get(userId);

            if (email && user != null && user.getEmail() != null) {
                outbox.enqueue(List.of(user.getEmail()), List.of(), subjectFor(n), emailBody(n), n.getId(), "n:" + n.getId() + ":" + userId);
            }
        }

        if (engine != null && !plan.isEmpty()) {
            engine.apply(plan, n, request);
        }

        afterCommit(() -> broadcaster.notifyUsers(notified));

        return Optional.of(n.getId());
    }

    /** Adds recipients to an existing notification (used by escalation). Returns how many were newly added. */
    @Transactional
    public int addRecipients(NotificationEntity notification, Set<String> userIds, Long escalationId, boolean inApp, boolean email) {
        int added = 0;
        List<String> pushed = new ArrayList<>();
        Map<String, AppUserEntity> byId = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc().stream()
                .collect(Collectors.toMap(AppUserEntity::getSubject, u -> u, (a, b) -> a));

        for (String userId : userIds) {
            AppUserEntity user = byId.get(userId);

            if (user == null) {
                continue;
            }

            boolean exists = userNotifications.findByNotificationIdAndRecipientUserId(notification.getId(), userId).isPresent();

            if (inApp && !exists) {
                UserNotificationEntity row = new UserNotificationEntity();
                row.setNotificationId(notification.getId());
                row.setRecipientUserId(userId);
                row.setDeliveredAt(clock.instant());
                row.setEscalationId(escalationId);
                userNotifications.save(row);
                pushed.add(userId);
                added++;
            }

            if (email && user.getEmail() != null) {
                outbox.enqueue(List.of(user.getEmail()), List.of(), "[Escalated] " + subjectFor(notification), emailBody(notification),
                        notification.getId(), "esc:" + notification.getId() + ":" + escalationId + ":" + userId);

                if (!inApp) {
                    added++;
                }
            }
        }

        afterCommit(() -> broadcaster.notifyUsers(pushed));

        return added;
    }

    // ------------------------------------------------------------------ text (always generic)

    static String subjectFor(NotificationEntity n) {
        return (n.getSeverity() == NotificationSeverity.CRITICAL ? "[Urgent] " : "") + "Prism: " + n.getCategory().label();
    }

    String emailBody(NotificationEntity n) {
        return n.getCategory().label() + (n.getBody() == null || n.getBody().isBlank() ? "" : "\n\n" + n.getBody())
                + "\n\nSign in to Prism to see the details: " + baseUrl + "/notifications\n\n"
                + "This message contains no patient information. You can change which notifications you receive by email under Notifications.";
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    action.run();
                }
            });
        } else {
            action.run();
        }
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
