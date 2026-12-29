package com.bms.processing.repository;

import com.bms.processing.entity.AuditEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface AuditEventRepository
        extends JpaRepository<AuditEventEntity, Long> {

    List<AuditEventEntity> findTop50ByOrderByCreatedAtDesc();

    List<AuditEventEntity> findByCaseRecordIdOrderByCreatedAtDesc(Long caseRecordId);

    List<AuditEventEntity> findByCaseRecordIdAndTimelineEventTrueOrderByCreatedAtDesc(Long caseRecordId);

    List<AuditEventEntity> findTop200ByTimelineEventFalseOrderByCreatedAtDesc();

    List<AuditEventEntity> findTop500ByOrderByCreatedAtDesc();

    // 10162026 Phase 2.1: events that belong to no case (configuration, accounts, system), readable without patient access
    List<AuditEventEntity> findTop500ByCaseRecordIdIsNullOrderByCreatedAtDesc();

    // 10162026 Phase 2: reconstructing workflow history of cases that moved before status events were recorded
    List<AuditEventEntity> findByCaseRecordIdInAndTimelineEventTrue(java.util.Collection<Long> caseRecordIds);

}