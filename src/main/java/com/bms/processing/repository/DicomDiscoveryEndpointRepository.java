package com.bms.processing.repository;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface DicomDiscoveryEndpointRepository extends JpaRepository<DicomDiscoveryEndpointEntity, Long> {

    List<DicomDiscoveryEndpointEntity> findAllByOrderByNameAsc();

    List<DicomDiscoveryEndpointEntity> findByEnabledTrueOrderByIdAsc();
}
