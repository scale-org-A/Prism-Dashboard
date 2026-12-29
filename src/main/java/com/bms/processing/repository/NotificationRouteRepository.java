package com.bms.processing.repository;

import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.model.NotificationCategory;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NotificationRouteRepository extends JpaRepository<NotificationRouteEntity, Long> {

    List<NotificationRouteEntity> findByCategory(NotificationCategory category);

    List<NotificationRouteEntity> findAllByOrderByCategoryAscIdAsc();
}
