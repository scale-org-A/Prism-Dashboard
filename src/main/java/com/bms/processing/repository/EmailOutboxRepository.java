package com.bms.processing.repository;

import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.model.EmailOutboxStatus;
import jakarta.persistence.LockModeType;
import jakarta.persistence.QueryHint;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.jpa.repository.QueryHints;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

public interface EmailOutboxRepository extends JpaRepository<EmailOutboxEntity, Long> {

    boolean existsByDedupeKey(String dedupeKey);

    /** Rows ready to send, locked so that two dispatchers can never claim the same row (SKIP LOCKED where supported). */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @QueryHints(@QueryHint(name = "jakarta.persistence.lock.timeout", value = "-2"))
    @Query("select e from EmailOutboxEntity e where e.status = com.bms.processing.model.EmailOutboxStatus.PENDING and e.nextAttemptAt <= :now order by e.nextAttemptAt asc")
    List<EmailOutboxEntity> lockDue(@Param("now") Instant now, Pageable page);

    /** Rows claimed long ago by a process that never finished (crash): they are released for another attempt. */
    List<EmailOutboxEntity> findByStatusAndClaimedAtBefore(EmailOutboxStatus status, Instant before);

    long countByStatus(EmailOutboxStatus status);

    List<EmailOutboxEntity> findByStatusOrderByCreatedAtDesc(EmailOutboxStatus status, Pageable page);

    List<EmailOutboxEntity> findByStatusOrderByNextAttemptAtAsc(EmailOutboxStatus status, Pageable page);

    long countByStatusAndNextAttemptAtBefore(EmailOutboxStatus status, Instant before);

    /**
     * 10182026: an email still waiting to be sent about a condition that has ended is not sent. Only PENDING rows are touched;
     * one that is being sent right now (SENDING) or was sent is left alone.
     */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update EmailOutboxEntity e set e.status = com.bms.processing.model.EmailOutboxStatus.DISCARDED, e.lastErrorType = 'RESOLVED_BEFORE_SENDING' "
            + "where e.notificationId in :ids and e.status = com.bms.processing.model.EmailOutboxStatus.PENDING")
    int discardPendingFor(@Param("ids") java.util.Collection<Long> ids);

    /** A rule that is switched off or deleted stops sending: its emails not yet sent are discarded (those already sent stay as history). */
    @org.springframework.transaction.annotation.Transactional
    @org.springframework.data.jpa.repository.Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update EmailOutboxEntity e set e.status = com.bms.processing.model.EmailOutboxStatus.DISCARDED, e.lastErrorType = 'RULE_SWITCHED_OFF' "
            + "where e.ruleId = :ruleId and e.status = com.bms.processing.model.EmailOutboxStatus.PENDING")
    int discardPendingForRule(@Param("ruleId") Long ruleId);

    long countByRuleIdAndStatus(Long ruleId, EmailOutboxStatus status);

    List<EmailOutboxEntity> findByRuleIdOrderByCreatedAtDesc(Long ruleId, Pageable page);
}
