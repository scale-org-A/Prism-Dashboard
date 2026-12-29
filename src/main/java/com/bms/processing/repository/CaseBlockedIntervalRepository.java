package com.bms.processing.repository;

import com.bms.processing.entity.CaseBlockedIntervalEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;

public interface CaseBlockedIntervalRepository extends JpaRepository<CaseBlockedIntervalEntity, Long> {

    List<CaseBlockedIntervalEntity> findByCaseRecordIdOrderByStartedAtAsc(Long caseRecordId);

    List<CaseBlockedIntervalEntity> findByCaseRecordIdIn(Collection<Long> caseRecordIds);

    @org.springframework.transaction.annotation.Transactional
    @Modifying
    @Query("delete from CaseBlockedIntervalEntity i where i.caseRecordId = :caseId")
    int deleteByCaseId(@Param("caseId") Long caseId);
}
