package com.bms.processing.repository;

import com.bms.processing.entity.BusinessCalendarHolidayEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BusinessCalendarHolidayRepository extends JpaRepository<BusinessCalendarHolidayEntity, Long> {

    List<BusinessCalendarHolidayEntity> findByCalendarIdOrderByHolidayDateAsc(Long calendarId);
}
