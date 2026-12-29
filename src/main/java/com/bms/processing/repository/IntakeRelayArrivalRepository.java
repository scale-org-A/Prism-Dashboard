package com.bms.processing.repository;

import com.bms.processing.entity.IntakeRelayArrivalEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface IntakeRelayArrivalRepository extends JpaRepository<IntakeRelayArrivalEntity, Long> {

    Optional<IntakeRelayArrivalEntity> findByStudyInstanceUid(String studyInstanceUid);

    Optional<IntakeRelayArrivalEntity> findByDiscoveredStudyId(Long discoveredStudyId);

    /** The arrival of a study, locked for the rest of the transaction: reports of one study are applied one after the other, never over each other. */
    @org.springframework.data.jpa.repository.Lock(jakarta.persistence.LockModeType.PESSIMISTIC_WRITE)
    @Query("select a from IntakeRelayArrivalEntity a where a.studyInstanceUid = :uid")
    Optional<IntakeRelayArrivalEntity> lockByStudyInstanceUid(String uid);

    boolean existsByDiscoveredStudyId(Long discoveredStudyId);

    /** Arrivals whose reports stopped long enough ago to be judged, oldest first, and whose retry time (if any) has come. */
    @Query("select a from IntakeRelayArrivalEntity a where a.state = com.bms.processing.entity.IntakeRelayArrivalEntity$State.ARRIVING "
            + "and a.lastEventAt <= :settledBefore and (a.nextAttemptAt is null or a.nextAttemptAt <= :now) order by a.lastEventAt asc")
    List<IntakeRelayArrivalEntity> dueToSettle(Instant settledBefore, Instant now);

    /** Settled arrivals whose metadata lookup is still pending and whose next try has come (the study is already reported; this only fills in its details). */
    @Query("select a from IntakeRelayArrivalEntity a where a.state = com.bms.processing.entity.IntakeRelayArrivalEntity$State.SETTLED "
            + "and a.lookupState = com.bms.processing.entity.IntakeRelayArrivalEntity$Lookup.PENDING and a.nextAttemptAt is not null and a.nextAttemptAt <= :now "
            + "order by a.nextAttemptAt asc")
    List<IntakeRelayArrivalEntity> lookupsDue(Instant now);

    long countByState(IntakeRelayArrivalEntity.State state);

    long countByLookupState(IntakeRelayArrivalEntity.Lookup lookup);

    List<IntakeRelayArrivalEntity> findTop100ByOrderByLastEventAtDesc();

    List<IntakeRelayArrivalEntity> findTop100ByLookupStateOrderByLastEventAtDesc(IntakeRelayArrivalEntity.Lookup lookup);
}
