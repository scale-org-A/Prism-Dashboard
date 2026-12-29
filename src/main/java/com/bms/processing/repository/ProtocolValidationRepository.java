package com.bms.processing.repository;

import com.bms.processing.entity.ProtocolValidationEntity;
import com.bms.processing.model.ValidationResult;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

public interface ProtocolValidationRepository extends JpaRepository<ProtocolValidationEntity, Long> {

    List<ProtocolValidationEntity> findByStudyId(Long studyId);

    List<ProtocolValidationEntity> findByStudyIdIn(java.util.Collection<Long> studyIds);

    Optional<ProtocolValidationEntity> findByStudyIdAndRuleId(Long studyId, Long ruleId);

    List<ProtocolValidationEntity> findByCaseRecordId(Long caseRecordId);

    List<ProtocolValidationEntity> findByResultOrderByEvaluatedAtDesc(ValidationResult result);

    long countByResult(ValidationResult result);

    /** Results whose study was linked to a case that is being permanently deleted keep their study but lose the link. */
    @Transactional
    @Modifying
    @Query("update ProtocolValidationEntity v set v.caseRecordId = null, v.caseIssueId = null where v.caseRecordId = :caseId")
    int detachFromCase(@Param("caseId") Long caseId);
}
