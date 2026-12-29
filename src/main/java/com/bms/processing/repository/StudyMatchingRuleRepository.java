package com.bms.processing.repository;

import com.bms.processing.entity.StudyMatchingRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface StudyMatchingRuleRepository extends JpaRepository<StudyMatchingRuleEntity, Long> {

    Optional<StudyMatchingRuleEntity> findFirstByEndpointId(Long endpointId);

    Optional<StudyMatchingRuleEntity> findFirstByEndpointIdIsNull();
}
