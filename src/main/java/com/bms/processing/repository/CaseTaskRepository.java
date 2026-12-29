package com.bms.processing.repository;

import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.model.TaskStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface CaseTaskRepository extends JpaRepository<CaseTaskEntity, Long>, JpaSpecificationExecutor<CaseTaskEntity> {

    List<CaseTaskEntity> findByCaseRecordIdOrderByCreatedAtDesc(Long caseRecordId);

    List<CaseTaskEntity> findByRelatedIssueIdOrderByCreatedAtDesc(Long relatedIssueId);

    /** The task generated for a source object (for example an order), if there is one. */
    java.util.Optional<CaseTaskEntity> findBySourceTypeAndSourceRef(com.bms.processing.model.TaskSource sourceType, String sourceRef);

    List<CaseTaskEntity> findByAssigneeUserIdAndStatusInOrderByDueAtAsc(String assigneeUserId, Collection<TaskStatus> statuses);

    /** Active tasks whose due time has passed. */
    List<CaseTaskEntity> findByStatusInAndDueAtBefore(Collection<TaskStatus> statuses, Instant now);

    /** Active tasks due within a window that has not passed yet. */
    List<CaseTaskEntity> findByStatusInAndDueAtBetween(Collection<TaskStatus> statuses, Instant from, Instant to);

    long countByAssigneeUserIdAndStatusIn(String assigneeUserId, Collection<TaskStatus> statuses);

    @Transactional
    @Modifying
    @Query("delete from CaseTaskEntity t where t.caseRecordId = :caseId")
    int deleteByCaseRecordId(@Param("caseId") Long caseId);
}
