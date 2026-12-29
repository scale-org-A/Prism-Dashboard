package com.bms.processing.repository;

import com.bms.processing.entity.RuleHitEntity;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface RuleHitRepository extends JpaRepository<RuleHitEntity, Long> {

    List<RuleHitEntity> findByRuleIdOrderByMatchedAtDesc(Long ruleId, Pageable page);

    long countByRuleId(Long ruleId);

    List<RuleHitEntity> findByNotificationIdIn(Collection<Long> notificationIds);

    /** Hits not yet escalated whose rule asked for an escalation, from a recent period (the rule's own wait is applied by the caller). */
    @Query("select h from RuleHitEntity h, NotificationRuleEntity r where r.id = h.ruleId and h.escalatedAt is null "
            + "and r.escalateAfterMinutes is not null and h.matchedAt >= :since order by h.matchedAt asc")
    List<RuleHitEntity> openSince(@Param("since") Instant since);
}
