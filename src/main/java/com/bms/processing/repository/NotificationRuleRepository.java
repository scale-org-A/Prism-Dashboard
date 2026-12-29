package com.bms.processing.repository;

import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.service.notification.automation.NotificationTrigger;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface NotificationRuleRepository extends JpaRepository<NotificationRuleEntity, Long> {

    List<NotificationRuleEntity> findAllByOrderByNameAsc();

    Optional<NotificationRuleEntity> findByNameIgnoreCase(String name);

    List<NotificationRuleEntity> findByTriggerAndEnabledTrueOrderByIdAsc(NotificationTrigger trigger);

    List<NotificationRuleEntity> findByTemplateId(Long templateId);

    long countByTemplateId(Long templateId);

    /** 10202026 The rules whose in-app notification uses this template. */
    List<NotificationRuleEntity> findByInAppTemplateId(Long templateId);
}
