package com.bms.processing.repository;

import com.bms.processing.entity.IntakeRelayEventEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;

public interface IntakeRelayEventRepository extends JpaRepository<IntakeRelayEventEntity, Long> {

    boolean existsByEventId(String eventId);

    long countByReceivedAtAfter(Instant since);

    long countByOutcomeAndReceivedAtAfter(String outcome, Instant since);

    @org.springframework.transaction.annotation.Transactional
    @Modifying
    @Query("delete from IntakeRelayEventEntity e where e.receivedAt < :before")
    int deleteOlderThan(Instant before);

    @Query("select max(e.receivedAt) from IntakeRelayEventEntity e")
    Instant lastReceivedAt();
}
