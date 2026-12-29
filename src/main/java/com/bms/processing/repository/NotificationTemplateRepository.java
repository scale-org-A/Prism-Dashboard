package com.bms.processing.repository;

import com.bms.processing.entity.NotificationTemplateEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface NotificationTemplateRepository extends JpaRepository<NotificationTemplateEntity, Long> {

    List<NotificationTemplateEntity> findAllByOrderByNameAsc();

    Optional<NotificationTemplateEntity> findByNameIgnoreCase(String name);
}
