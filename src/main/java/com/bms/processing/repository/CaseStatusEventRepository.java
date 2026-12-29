package com.bms.processing.repository;

import com.bms.processing.entity.CaseStatusEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;

public interface CaseStatusEventRepository extends JpaRepository<CaseStatusEventEntity, Long> {

    List<CaseStatusEventEntity> findByCaseRecordIdOrderByOccurredAtAsc(Long caseRecordId);

    List<CaseStatusEventEntity> findByCaseRecordIdIn(Collection<Long> caseRecordIds);

    @Transactional
    @Modifying
    @Query("delete from CaseStatusEventEntity e where e.caseRecordId = :caseId")
    int deleteByCaseRecordId(@Param("caseId") Long caseId);
}
