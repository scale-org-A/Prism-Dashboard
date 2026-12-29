package com.bms.processing.service.notification;

import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.CaseRelatedDataPurger;
import org.springframework.stereotype.Component;

/**
 * Removes the notifications that point at a case being permanently deleted, in the same transaction. Deliveries and
 * escalation records go with their notification (foreign keys cascade). Queued emails hold no case reference or patient
 * data by design, so they are left alone.
 */
@Component
public class NotificationCasePurger implements CaseRelatedDataPurger {

    private final UserNotificationRepository userNotifications;
    private final NotificationRepository notifications;

    public NotificationCasePurger(UserNotificationRepository userNotifications, NotificationRepository notifications) {
        this.userNotifications = userNotifications;
        this.notifications = notifications;
    }

    @Override
    public void purge(Long caseId) {
        userNotifications.deleteByCaseRecordId(caseId);
        notifications.deleteByCaseRecordId(caseId);
    }
}
