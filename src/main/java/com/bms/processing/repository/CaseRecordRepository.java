package com.bms.processing.repository;

import com.bms.processing.entity.CaseRecordEntity;
import org.springframework.data.jpa.repository.JpaRepository;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;
import java.time.LocalDate;
import java.time.LocalDateTime;

public interface CaseRecordRepository extends JpaRepository<CaseRecordEntity, Long> {

        //adding in for issue 22 fix, for redundant studyuid checking and blocking repeated connections.
        boolean existsByStudyInstanceUidAndIdNot(
                String studyInstanceUid,
                Long id
        );

        // 10162026 Phase 2 study discovery: candidate cases for matching a discovered study. Pending-deletion
        // patients are excluded by the caller's deletionStatus argument.
        List<CaseRecordEntity> findByStudyInstanceUidAndDeletionStatus(String studyInstanceUid, String deletionStatus);

        List<CaseRecordEntity> findByPatientIdIgnoreCaseAndDeletionStatus(String patientId, String deletionStatus);

        List<CaseRecordEntity> findByAccessionNumberIgnoreCaseAndDeletionStatus(String accessionNumber, String deletionStatus);

        List<CaseRecordEntity> findByPatientLastNameIgnoreCaseAndDateOfBirthAndDeletionStatus(
                String patientLastName,
                LocalDate dateOfBirth,
                String deletionStatus
        );

        @Modifying(clearAutomatically = true, flushAutomatically = true)
        @Query("""
                update CaseRecordEntity c
                set c.imekaStatus = :status,
                        c.imekaSentDate = :sentDate,
                        c.imekaUploadedDate = :uploadedDate
                where c.id = :caseRecordId
                """)

        int markImekaUploadedFromReport(
                @Param("caseRecordId") Long caseRecordId,
                @Param("status") ThirdPartyStatus status,
                @Param("sentDate") LocalDate sentDate,
                @Param("uploadedDate") LocalDateTime uploadedDate
        );

        // Normal dashboard patients - 09292026
        List<CaseRecordEntity> findByDeletionStatusOrderByIdDesc(
                String deletionStatus
        );

        // Admin deletion management
        List<CaseRecordEntity> findByDeletionStatusOrderByDeletionRequestedAtDesc(
                String deletionStatus
        );

        boolean existsByIdAndDeletionStatus(Long id, String deletionStatus);

        boolean existsByIdAndPatientStatus(Long id, PatientStatus patientStatus);

        /** Row lock for operations that must not interleave (corrections). */
        @Lock(LockModeType.PESSIMISTIC_WRITE)
        @Query("select c from CaseRecordEntity c where c.id = :id")
        Optional<CaseRecordEntity> findByIdForUpdate(@Param("id") Long id);
}
