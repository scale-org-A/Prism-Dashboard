package com.bms.processing.repository;

import com.bms.processing.entity.HealthCheckResultEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface HealthCheckResultRepository extends JpaRepository<HealthCheckResultEntity, Long> {

    List<HealthCheckResultEntity> findByComponentIdOrderByCheckedAtDesc(Long componentId, Pageable page);

    long countByComponentId(Long componentId);

    @Modifying
    @Query("delete from HealthCheckResultEntity r where r.componentId = :componentId")
    int deleteByComponentId(@Param("componentId") Long componentId);

    /** One statement, no rows loaded: pruning runs while checks are still writing. */
    @Modifying
    @Query("delete from HealthCheckResultEntity r where r.checkedAt < :before")
    int deleteOlderThan(@Param("before") Instant before);
}
