package com.bms.processing.repository;

import com.bms.processing.entity.HealthComponentEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface HealthComponentRepository extends JpaRepository<HealthComponentEntity, Long> {

    Optional<HealthComponentEntity> findByComponentKey(String componentKey);

    List<HealthComponentEntity> findAllByOrderBySystemNameAscDisplayNameAsc();

    List<HealthComponentEntity> findByEnabledTrueOrderByIdAsc();
}
