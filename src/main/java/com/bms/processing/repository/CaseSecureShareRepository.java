package com.bms.processing.repository;

import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface CaseSecureShareRepository
        extends JpaRepository<CaseSecureShareEntity, Long> {

    Optional<CaseSecureShareEntity> findByTokenHash(String tokenHash);

    List<CaseSecureShareEntity> findByCaseRecordIdOrderByCreatedAtDesc(
            Long caseRecordId
    );

    List<CaseSecureShareEntity> findByCaseRecordId(Long caseRecordId);

    /** Shares that include any of the given patient files (for the shares of a patient order). */
    @Query("""
            select distinct s
            from CaseSecureShareEntity s
            join s.files f
            where f.id in :fileIds
            order by s.createdAt desc
            """)
    List<CaseSecureShareEntity> findByFileIds(@Param("fileIds") java.util.Collection<Long> fileIds);

    // 10162026 Phase 2: shares about to expire (not revoked), for the expiry reminder
    List<CaseSecureShareEntity> findByRevokedAtIsNullAndExpiresAtBetween(java.time.LocalDateTime from, java.time.LocalDateTime to);

    /** Serializes concurrent downloads so max-download limits cannot be raced past. */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from CaseSecureShareEntity s where s.id = :id")
    Optional<CaseSecureShareEntity> findByIdForUpdate(@Param("id") Long id);

    /** True if the share's patient is in the given deletion state; avoids lazy-loading the case. */
    @Query("""
            select count(s) > 0
            from CaseSecureShareEntity s
            where s.id = :shareId
              and s.caseRecord.deletionStatus = :deletionStatus
            """)
    boolean existsByIdAndCaseDeletionStatus(
            @Param("shareId") Long shareId,
            @Param("deletionStatus") String deletionStatus
    );

    @Query("select s.caseRecord.id from CaseSecureShareEntity s where s.id = :shareId")
    Long findCaseRecordId(@Param("shareId") Long shareId);

    /** The file only if it belongs to this exact share; no lazy collection or detached state involved. */
    @Query("""
            select f
            from CaseSecureShareEntity s
            join s.files f
            where s.id = :shareId
              and f.id = :fileId
            """)
    Optional<PatientFileEntity> findFileInShare(
            @Param("shareId") Long shareId,
            @Param("fileId") Long fileId
    );

    /** Files of a share, loaded in their own query so callers need no open session. */
    @Query("""
            select f
            from CaseSecureShareEntity s
            join s.files f
            where s.id = :shareId
            order by f.id
            """)
    List<PatientFileEntity> findFilesByShareId(@Param("shareId") Long shareId);
}
