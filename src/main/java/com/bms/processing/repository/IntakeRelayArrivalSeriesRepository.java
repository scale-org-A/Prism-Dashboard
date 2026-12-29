package com.bms.processing.repository;

import com.bms.processing.entity.IntakeRelayArrivalSeriesEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface IntakeRelayArrivalSeriesRepository extends JpaRepository<IntakeRelayArrivalSeriesEntity, IntakeRelayArrivalSeriesEntity.Key> {

    boolean existsByArrivalIdAndSeriesInstanceUid(Long arrivalId, String seriesInstanceUid);

    long countByArrivalId(Long arrivalId);
}
