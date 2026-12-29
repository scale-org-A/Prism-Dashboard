package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.notification.NotificationBroadcaster;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.Clock;
import java.util.Collection;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Closes notifications whose condition has ended. The record stays (history); it only leaves the active lists and the bell.
 *
 * Safe to call repeatedly and from several places at once: the state check is part of the database statement, so a
 * notification is resolved exactly once and keeps the first reason. Resolving sends no email; an email that was still
 * waiting to be sent about the ended condition is discarded instead of being sent late. Open sessions of the people who had
 * the notification are told so their bell updates. Internal component: the callers are event listeners and jobs.
 */
@Component
public class NotificationResolver {

    private final NotificationRepository notifications;
    private final UserNotificationRepository userNotifications;
    private final EmailOutboxRepository outbox;
    private final NotificationBroadcaster broadcaster;
    private final Clock clock;

    public NotificationResolver(
            NotificationRepository notifications,
            UserNotificationRepository userNotifications,
            EmailOutboxRepository outbox,
            NotificationBroadcaster broadcaster,
            Clock clock
    ) {
        this.notifications = notifications;
        this.userNotifications = userNotifications;
        this.outbox = outbox;
        this.broadcaster = broadcaster;
        this.clock = clock;
    }

    /** @return how many notifications this call resolved (those already resolved are not counted and not changed) */
    @Transactional
    public int resolve(Collection<Long> ids, ResolutionReason reason) {
        if (ids == null || ids.isEmpty()) {
            return 0;
        }

        int resolved = notifications.resolve(ids, clock.instant(), reason.name());

        if (resolved > 0) {
            outbox.discardPendingFor(ids);

            Set<String> affected = userNotifications.findByNotificationIdIn(ids).stream()
                    .map(UserNotificationEntity::getRecipientUserId).collect(Collectors.toSet());

            afterCommit(() -> broadcaster.notifyUsers(affected));
        }

        return resolved;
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
}
