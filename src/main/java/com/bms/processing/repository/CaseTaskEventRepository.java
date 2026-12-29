package com.bms.processing.repository;

import com.bms.processing.entity.CaseTaskEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

public interface CaseTaskEventRepository extends JpaRepository<CaseTaskEventEntity, Long> {

    List<CaseTaskEventEntity> findByTaskIdOrderByCreatedAtAsc(Long taskId);

    @Transactional
    @Modifying
    @Query("delete from CaseTaskEventEntity e where e.taskId in (select t.id from CaseTaskEntity t where t.caseRecordId = :caseId)")
    int deleteByCaseRecordId(@Param("caseId") Long caseId);
}
