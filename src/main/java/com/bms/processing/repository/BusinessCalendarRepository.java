package com.bms.processing.repository;

import com.bms.processing.entity.BusinessCalendarEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BusinessCalendarRepository extends JpaRepository<BusinessCalendarEntity, Long> {

    List<BusinessCalendarEntity> findByActiveTrueOrderByNameAsc();
}
