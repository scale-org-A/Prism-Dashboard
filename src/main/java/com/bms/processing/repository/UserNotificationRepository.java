package com.bms.processing.repository;

import com.bms.processing.entity.UserNotificationEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface UserNotificationRepository extends JpaRepository<UserNotificationEntity, Long> {

    Optional<UserNotificationEntity> findByNotificationIdAndRecipientUserId(Long notificationId, String recipientUserId);

    List<UserNotificationEntity> findByNotificationId(Long notificationId);

    List<UserNotificationEntity> findByNotificationIdIn(Collection<Long> notificationIds);

    long countByRecipientUserIdAndReadAtIsNull(String recipientUserId);

    /** The bell: unread, not hidden by the recipient, and the condition still applies. */
    @Query("select count(u) from UserNotificationEntity u, NotificationEntity n where n.id = u.notificationId "
            + "and u.recipientUserId = :user and u.readAt is null and u.dismissedAt is null "
            + "and n.state = com.bms.processing.model.NotificationLifecycle.ACTIVE")
    long countUnreadActive(@Param("user") String user);

    List<UserNotificationEntity> findByRecipientUserIdOrderByDeliveredAtDesc(String recipientUserId);

    @Transactional
    @Modifying
    @Query("update UserNotificationEntity u set u.readAt = :at where u.recipientUserId = :user and u.readAt is null")
    int markAllRead(@Param("user") String user, @Param("at") Instant at);

    @Transactional
    @Modifying
    @Query("delete from UserNotificationEntity u where u.notificationId in (select n.id from NotificationEntity n where n.caseRecordId = :caseId)")
    int deleteByCaseRecordId(@Param("caseId") Long caseId);
}
