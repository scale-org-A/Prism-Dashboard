package com.bms.processing.repository;

import com.bms.processing.entity.SlaPolicyEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface SlaPolicyRepository extends JpaRepository<SlaPolicyEntity, Long> {

    List<SlaPolicyEntity> findByEnabledTrue();

    List<SlaPolicyEntity> findAllByOrderByStageAscNameAsc();
}
