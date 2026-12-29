package com.bms.processing.repository;

import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface PatientOrderFileRepository extends JpaRepository<PatientOrderFileEntity, Long> {

    List<PatientOrderFileEntity> findByOrderIdOrderByUploadedAtAscIdAsc(Long orderId);

    List<PatientOrderFileEntity> findByOrderIdAndPurgedAtIsNull(Long orderId);

    long countByOrderIdAndKindAndPurgedAtIsNull(Long orderId, OrderFileKind kind);

    List<PatientOrderFileEntity> findByPatientFileIdIn(Collection<Long> patientFileIds);

    @Transactional
    @Modifying
    @Query("delete from PatientOrderFileEntity f where f.orderId in :orderIds")
    int deleteByOrderIds(@Param("orderIds") Collection<Long> orderIds);
}
