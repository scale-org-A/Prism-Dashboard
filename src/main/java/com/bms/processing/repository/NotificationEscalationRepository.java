package com.bms.processing.repository;

import com.bms.processing.entity.NotificationEscalationEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NotificationEscalationRepository extends JpaRepository<NotificationEscalationEntity, Long> {

    boolean existsByNotificationIdAndRuleId(Long notificationId, Long ruleId);

    List<NotificationEscalationEntity> findByNotificationId(Long notificationId);
}
