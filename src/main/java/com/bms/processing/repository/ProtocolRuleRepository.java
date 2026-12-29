package com.bms.processing.repository;

import com.bms.processing.entity.ProtocolRuleEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ProtocolRuleRepository extends JpaRepository<ProtocolRuleEntity, Long> {

    List<ProtocolRuleEntity> findAllByOrderByNameAscIdAsc();

    List<ProtocolRuleEntity> findByEnabledTrueOrderByIdAsc();
}
