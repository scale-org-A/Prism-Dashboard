package com.bms.processing.repository;

import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.StudyCompleteness;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface DiscoveredStudyRepository
        extends JpaRepository<DiscoveredStudyEntity, Long>, JpaSpecificationExecutor<DiscoveredStudyEntity> {

    Optional<DiscoveredStudyEntity> findByEndpointIdAndStudyInstanceUid(Long endpointId, String studyInstanceUid);

    List<DiscoveredStudyEntity> findByMatchCaseId(Long matchCaseId);

    // 10162026 Phase 2.1: the studies that refer to a case, for its Upcoming state and the Mark Received gate
    List<DiscoveredStudyEntity> findByMatchCaseIdAndReviewStatusNot(Long matchCaseId, com.bms.processing.model.StudyReviewStatus excluded);

    // 10162026 Phase 2.1: studies no case accounts for (the "needs matching" list), and dismissed ones that can be reopened
    List<DiscoveredStudyEntity> findByReviewStatusInAndMatchCaseIdIsNullAndCreatedCaseIdIsNullOrderByLastSeenAtDesc(
            java.util.Collection<com.bms.processing.model.StudyReviewStatus> statuses, org.springframework.data.domain.Pageable page);

    List<DiscoveredStudyEntity> findByReviewStatusOrderByLastSeenAtDesc(
            com.bms.processing.model.StudyReviewStatus status, org.springframework.data.domain.Pageable page);

    List<DiscoveredStudyEntity> findByMatchCaseIdInAndReviewStatusNot(
            java.util.Collection<Long> matchCaseIds, com.bms.processing.model.StudyReviewStatus excluded);

    /** Studies still being observed that this cycle did not see again (they may have left the polled date window). */
    List<DiscoveredStudyEntity> findByEndpointIdAndCompletenessAndLastSeenAtBefore(
            Long endpointId, StudyCompleteness completeness, Instant before);

    // Possible duplicates. These are two separate queries that are only run when their arguments exist: PostgreSQL
    // cannot infer the type of a null bind parameter in "(:x is not null and ...)", which H2 tolerates.
    List<DiscoveredStudyEntity> findByAccessionNumberAndStudyInstanceUidNotAndReviewStatusNot(
            String accessionNumber, String studyInstanceUid, com.bms.processing.model.StudyReviewStatus excluded);

    List<DiscoveredStudyEntity> findByPatientIdAndStudyDateAndStudyInstanceUidNotAndReviewStatusNot(
            String patientId, LocalDate studyDate, String studyInstanceUid, com.bms.processing.model.StudyReviewStatus excluded);

    @org.springframework.transaction.annotation.Transactional
    @Modifying
    @Query("""
            update DiscoveredStudyEntity s
            set s.matchCaseId = null, s.reviewStatus = com.bms.processing.model.StudyReviewStatus.DISCOVERED,
                s.caseAutoCreateBlocked = true, s.identityVerified = false, s.associationVerified = false,
                s.completenessVerified = false, s.verifiedBy = null, s.verifiedAt = null
            where s.matchCaseId = :caseId
            """)
    int detachFromCase(@Param("caseId") Long caseId);

    /** Studies whose completeness is one of the given states, newest first (used by the protocol validation job). */
    List<DiscoveredStudyEntity> findByCompletenessInOrderByLastChangedAtDesc(
            java.util.Collection<StudyCompleteness> completeness, org.springframework.data.domain.Pageable page);

    long countByReviewStatus(com.bms.processing.model.StudyReviewStatus status);

    long countByCompleteness(StudyCompleteness completeness);
}
