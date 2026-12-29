package com.bms.processing.service.notification;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.NotificationState;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.CurrentUserService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * A person's own notifications: list, read state, acknowledgement. Every method works only on rows addressed to the
 * signed-in person; ids that belong to someone else are treated as not found. Reading needs an application role (or
 * SYSTEM_ADMIN, who receives system notifications).
 */
@Service
public class NotificationQueryService {

    public record Item(Long id, NotificationEntity notification, Instant deliveredAt, Instant readAt, Instant acknowledgedAt, boolean escalated,
                       Instant dismissedAt) {

        public Item(Long id, NotificationEntity notification, Instant deliveredAt, Instant readAt, Instant acknowledgedAt, boolean escalated) {
            this(id, notification, deliveredAt, readAt, acknowledgedAt, escalated, null);
        }

        /** Resolved is the same for everybody; dismissed is this recipient only. Resolved wins, because the end of the condition is what matters. */
        public NotificationState state() {
            return notification.isResolved() ? NotificationState.RESOLVED : dismissedAt != null ? NotificationState.DISMISSED : NotificationState.ACTIVE;
        }

        public boolean unread() {
            return readAt == null;
        }

        /** HIGH and CRITICAL notifications ask to be acknowledged; NORMAL and INFO are simply read. */
        public boolean needsAcknowledgment() {
            return acknowledgedAt == null && state() == NotificationState.ACTIVE && notification.getSeverity().atLeast(NotificationSeverity.HIGH);
        }
    }

    /** Which notifications a list shows: the ones that need attention (the default), or history. */
    public enum StateView {
        ACTIVE, RESOLVED, DISMISSED, ALL
    }

    public record Filter(boolean unreadOnly, boolean needsAcknowledgmentOnly, NotificationCategory category,
                         NotificationSeverity minSeverity, Long caseId, StateView stateView) {

        public Filter(boolean unreadOnly, boolean needsAcknowledgmentOnly, NotificationCategory category,
                      NotificationSeverity minSeverity, Long caseId) {
            this(unreadOnly, needsAcknowledgmentOnly, category, minSeverity, caseId, StateView.ACTIVE);
        }

        /** The default list: what still needs attention. Resolved and dismissed notifications are history. */
        public static Filter all() {
            return new Filter(false, false, null, null, null, StateView.ACTIVE);
        }

        public Filter withStateView(StateView view) {
            return new Filter(unreadOnly, needsAcknowledgmentOnly, category, minSeverity, caseId, view);
        }
    }

    static final int LIMIT = 500;

    private final UserNotificationRepository userNotifications;
    private final NotificationRepository notifications;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public NotificationQueryService(
            UserNotificationRepository userNotifications,
            NotificationRepository notifications,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.userNotifications = userNotifications;
        this.notifications = notifications;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<Item> list(Filter filter) {
        List<UserNotificationEntity> rows = userNotifications.findByRecipientUserIdOrderByDeliveredAtDesc(currentUser.getActorId());

        if (rows.size() > LIMIT) {
            rows = rows.subList(0, LIMIT);
        }

        Map<Long, NotificationEntity> byId = notifications.findAllById(rows.stream().map(UserNotificationEntity::getNotificationId).toList())
                .stream().collect(Collectors.toMap(NotificationEntity::getId, Function.identity()));

        List<Item> items = new ArrayList<>();

        for (UserNotificationEntity row : rows) {
            NotificationEntity n = byId.get(row.getNotificationId());

            if (n == null) {
                continue;
            }

            Item item = new Item(row.getId(), n, row.getDeliveredAt(), row.getReadAt(), row.getAcknowledgedAt(), row.getEscalationId() != null,
                    row.getDismissedAt());

            if (!matches(filter.stateView(), item.state())) {
                continue;
            }

            if (filter.unreadOnly() && !item.unread()) {
                continue;
            }

            if (filter.needsAcknowledgmentOnly() && !item.needsAcknowledgment()) {
                continue;
            }

            if (filter.category() != null && n.getCategory() != filter.category()) {
                continue;
            }

            if (filter.minSeverity() != null && !n.getSeverity().atLeast(filter.minSeverity())) {
                continue;
            }

            if (filter.caseId() != null && !filter.caseId().equals(n.getCaseRecordId())) {
                continue;
            }

            items.add(item);
        }

        return items;
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public long unreadCount() {
        return userNotifications.countUnreadActive(currentUser.getActorId());
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<Item> latest(int count) {
        List<Item> all = list(Filter.all());

        return all.size() <= count ? all : all.subList(0, count);
    }

    @Transactional
    @PreAuthorize("@access.canReadOperations(authentication)")
    public void markRead(Long userNotificationId) {
        UserNotificationEntity row = own(userNotificationId);

        if (row.getReadAt() == null) {
            row.setReadAt(clock.instant());
            userNotifications.save(row);
        }
    }

    @Transactional
    @PreAuthorize("@access.canReadOperations(authentication)")
    public int markAllRead() {
        return userNotifications.markAllRead(currentUser.getActorId(), clock.instant());
    }

    /**
     * Hides a notification from the signed-in person's own active list. Nothing else changes: the condition is not resolved,
     * other recipients still see it, and it still escalates if nobody acknowledges it. It stays under Dismissed and can be restored.
     */
    @Transactional
    @PreAuthorize("@access.canReadOperations(authentication)")
    public void dismiss(Long userNotificationId) {
        UserNotificationEntity row = own(userNotificationId);

        if (row.getDismissedAt() == null) {
            row.setDismissedAt(clock.instant());
            userNotifications.save(row);
        }
    }

    /** Puts a notification the signed-in person dismissed back in their active list (if its condition still applies). */
    @Transactional
    @PreAuthorize("@access.canReadOperations(authentication)")
    public void restore(Long userNotificationId) {
        UserNotificationEntity row = own(userNotificationId);

        if (row.getDismissedAt() != null) {
            row.setDismissedAt(null);
            userNotifications.save(row);
        }
    }

    /** Acknowledging also marks it read. An acknowledgement by anyone stops escalation of the notification. */
    @Transactional
    @PreAuthorize("@access.canReadOperations(authentication)")
    public void acknowledge(Long userNotificationId) {
        UserNotificationEntity row = own(userNotificationId);
        Instant now = clock.instant();

        if (row.getAcknowledgedAt() == null) {
            row.setAcknowledgedAt(now);
        }

        if (row.getReadAt() == null) {
            row.setReadAt(now);
        }

        userNotifications.save(row);
    }

    private static boolean matches(StateView view, NotificationState state) {
        return switch (view == null ? StateView.ACTIVE : view) {
            case ALL -> true;
            case ACTIVE -> state == NotificationState.ACTIVE;
            case RESOLVED -> state == NotificationState.RESOLVED;
            case DISMISSED -> state == NotificationState.DISMISSED;
        };
    }

    private UserNotificationEntity own(Long id) {
        return userNotifications.findById(id)
                .filter(r -> r.getRecipientUserId().equals(currentUser.getActorId()))
                .orElseThrow(() -> new IllegalArgumentException("Notification not found."));
    }
}
