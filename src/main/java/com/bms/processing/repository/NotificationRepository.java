package com.bms.processing.repository;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationLifecycle;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface NotificationRepository extends JpaRepository<NotificationEntity, Long> {

    boolean existsByDedupeKey(String dedupeKey);

    List<NotificationEntity> findByCreatedAtAfterOrderByCreatedAtAsc(Instant after);

    List<NotificationEntity> findByCategoryAndCreatedAtBetween(NotificationCategory category, Instant from, Instant to);

    // 10182026 lifecycle: the notifications whose condition may have ended
    List<NotificationEntity> findByStateAndCategoryIn(NotificationLifecycle state, Collection<NotificationCategory> categories);

    List<NotificationEntity> findByStateAndCaseRecordIdAndCategoryIn(NotificationLifecycle state, Long caseRecordId,
                                                                     Collection<NotificationCategory> categories);

    List<NotificationEntity> findByStateAndStudyIdAndCategoryIn(NotificationLifecycle state, Long studyId,
                                                                Collection<NotificationCategory> categories);

    List<NotificationEntity> findByStateAndTaskIdAndCategoryIn(NotificationLifecycle state, Long taskId,
                                                               Collection<NotificationCategory> categories);

    /** Every notification raised for one condition: the key itself and its later cycles ("key:1", "key:2" ...). */
    @Query("select n from NotificationEntity n where n.dedupeKey = :key or n.dedupeKey like concat(:key, ':%')")
    List<NotificationEntity> findOfCondition(@Param("key") String key);

    /**
     * Resolves the given notifications that are still ACTIVE and returns how many this call resolved. The state check is part
     * of the statement, so two callers resolving the same row at once resolve it exactly once and the first reason stays.
     */
    @Transactional
    @Modifying(flushAutomatically = true, clearAutomatically = true)
    @Query("update NotificationEntity n set n.state = com.bms.processing.model.NotificationLifecycle.RESOLVED, n.resolvedAt = :at, "
            + "n.resolvedReason = :reason where n.id in :ids and n.state = com.bms.processing.model.NotificationLifecycle.ACTIVE")
    int resolve(@Param("ids") Collection<Long> ids, @Param("at") Instant at, @Param("reason") String reason);

    @Transactional
    @Modifying
    @Query("delete from NotificationEntity n where n.caseRecordId = :caseId")
    int deleteByCaseRecordId(@Param("caseId") Long caseId);
}
