package com.bms.processing.repository;

import com.bms.processing.entity.EscalationRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EscalationRuleRepository extends JpaRepository<EscalationRuleEntity, Long> {

    List<EscalationRuleEntity> findByEnabledTrue();

    List<EscalationRuleEntity> findAllByOrderByCategoryAscAfterMinutesAsc();
}
