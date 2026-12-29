package com.bms.processing.repository;

import com.bms.processing.entity.ProtocolRequirementEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ProtocolRequirementRepository extends JpaRepository<ProtocolRequirementEntity, Long> {

    List<ProtocolRequirementEntity> findByRuleIdOrderByPositionAscIdAsc(Long ruleId);

    long countByRuleId(Long ruleId);

    void deleteByRuleId(Long ruleId);
}
