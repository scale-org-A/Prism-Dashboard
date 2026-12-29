package com.bms.processing.repository;

import com.bms.processing.entity.FileCleanupTaskEntity;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface FileCleanupTaskRepository extends JpaRepository<FileCleanupTaskEntity, Long> {

    List<FileCleanupTaskEntity> findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(
            String status,
            LocalDateTime now
    );

    long countByStatus(String status);

    List<FileCleanupTaskEntity> findByStatusOrderByIdAsc(String status);
}
