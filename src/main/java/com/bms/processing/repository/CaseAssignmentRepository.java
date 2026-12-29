package com.bms.processing.repository;

import com.bms.processing.entity.CaseAssignmentEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface CaseAssignmentRepository extends JpaRepository<CaseAssignmentEntity, Long> {

    Optional<CaseAssignmentEntity> findByCaseRecordId(Long caseRecordId);

    List<CaseAssignmentEntity> findByCaseRecordIdIn(Collection<Long> caseRecordIds);

    List<CaseAssignmentEntity> findByOwnerUserId(String ownerUserId);

    @Transactional
    @Modifying
    @Query("delete from CaseAssignmentEntity a where a.caseRecordId = :caseId")
    int deleteByCaseRecordId(@Param("caseId") Long caseId);
}
