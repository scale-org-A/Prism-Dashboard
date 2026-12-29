package com.bms.processing.repository;

import com.bms.processing.entity.PatientOrderEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface PatientOrderEventRepository extends JpaRepository<PatientOrderEventEntity, Long> {

    List<PatientOrderEventEntity> findByOrderIdOrderByCreatedAtAscIdAsc(Long orderId);

    @Transactional
    @Modifying
    @Query("delete from PatientOrderEventEntity e where e.orderId in :orderIds")
    int deleteByOrderIds(@Param("orderIds") Collection<Long> orderIds);
}
