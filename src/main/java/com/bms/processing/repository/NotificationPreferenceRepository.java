package com.bms.processing.repository;

import com.bms.processing.entity.NotificationPreferenceEntity;
import com.bms.processing.model.NotificationCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface NotificationPreferenceRepository extends JpaRepository<NotificationPreferenceEntity, Long> {

    List<NotificationPreferenceEntity> findByUserId(String userId);

    List<NotificationPreferenceEntity> findByCategoryAndUserIdIn(NotificationCategory category, Collection<String> userIds);

    Optional<NotificationPreferenceEntity> findByUserIdAndCategory(String userId, NotificationCategory category);
}
