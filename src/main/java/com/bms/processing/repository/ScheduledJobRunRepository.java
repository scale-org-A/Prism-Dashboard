package com.bms.processing.repository;

import com.bms.processing.entity.ScheduledJobRunEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

public interface ScheduledJobRunRepository extends JpaRepository<ScheduledJobRunEntity, Long> {

    Optional<ScheduledJobRunEntity> findFirstByJobNameOrderByStartedAtDesc(String jobName);

    Optional<ScheduledJobRunEntity> findFirstByJobNameAndStatusOrderByStartedAtDesc(
            String jobName, ScheduledJobRunEntity.Status status);

    List<ScheduledJobRunEntity> findByStatusOrderByStartedAtDesc(ScheduledJobRunEntity.Status status, Pageable pageable);

    List<ScheduledJobRunEntity> findByJobNameOrderByStartedAtDesc(String jobName, Pageable pageable);

    @Modifying
    @Query("delete from ScheduledJobRunEntity r where r.startedAt < :cutoff")
    int deleteOlderThan(@Param("cutoff") Instant cutoff);
}
