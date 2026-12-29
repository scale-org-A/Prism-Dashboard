package com.bms.processing.repository;

import com.bms.processing.entity.UserDashboardPreferenceEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserDashboardPreferenceRepository extends JpaRepository<UserDashboardPreferenceEntity, Long> {

    Optional<UserDashboardPreferenceEntity> findByKeycloakUserId(String keycloakUserId);

    long deleteByKeycloakUserId(String keycloakUserId);
}
