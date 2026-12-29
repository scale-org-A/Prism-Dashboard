package com.bms.processing.repository;

import com.bms.processing.entity.EmailDeliveryAttemptEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface EmailDeliveryAttemptRepository extends JpaRepository<EmailDeliveryAttemptEntity, Long> {

    List<EmailDeliveryAttemptEntity> findByOutboxIdOrderByAttemptNoAsc(Long outboxId);
}
