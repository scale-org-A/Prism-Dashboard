package com.bms.processing.repository;

import com.bms.processing.entity.CaseAssignmentEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface CaseAssignmentEventRepository extends JpaRepository<CaseAssignmentEventEntity, Long> {

    List<CaseAssignmentEventEntity> findByCaseRecordIdOrderByCreatedAtDesc(Long caseRecordId);

    /** Newest first; events written in the same instant keep the order they were written in. */
    List<CaseAssignmentEventEntity> findByCaseRecordIdOrderByCreatedAtDescIdDesc(Long caseRecordId);

    @Transactional
    @Modifying
    @Query("delete from CaseAssignmentEventEntity e where e.caseRecordId = :caseId")
    int deleteByCaseRecordId(@Param("caseId") Long caseId);
}
