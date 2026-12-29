package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/**
 * A rule acted on a notification. One row per (rule, notification): it is how a rule's history is shown, how an escalation finds
 * the notifications still waiting for someone, and why a rule can never act twice on the same event.
 */
@Entity
@Table(name = "notification_rule_hit",
        uniqueConstraints = @UniqueConstraint(name = "uk_notification_rule_hit", columnNames = {"rule_id", "notification_id"}))
public class RuleHitEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Column(name = "notification_id", nullable = false)
    private Long notificationId;

    @Column(name = "matched_at", nullable = false)
    private Instant matchedAt;

    @Column(name = "escalated_at")
    private Instant escalatedAt;

    /** How many intended recipients could not be reached (no address, not a known person ...). */
    @Column(name = "unreached_count", nullable = false)
    private int unreachedCount;

    /** The short facts of the event (order type, vendor, deadline ...) as JSON, so an escalation can fill its message the same way. */
    @Column(columnDefinition = "TEXT")
    private String facts;

    public Long getId() {
        return id;
    }

    public Long getRuleId() {
        return ruleId;
    }

    public void setRuleId(Long ruleId) {
        this.ruleId = ruleId;
    }

    public Long getNotificationId() {
        return notificationId;
    }

    public void setNotificationId(Long notificationId) {
        this.notificationId = notificationId;
    }

    public Instant getMatchedAt() {
        return matchedAt;
    }

    public void setMatchedAt(Instant matchedAt) {
        this.matchedAt = matchedAt;
    }

    public Instant getEscalatedAt() {
        return escalatedAt;
    }

    public void setEscalatedAt(Instant escalatedAt) {
        this.escalatedAt = escalatedAt;
    }

    public String getFacts() {
        return facts;
    }

    public void setFacts(String facts) {
        this.facts = facts;
    }

    public int getUnreachedCount() {
        return unreachedCount;
    }

    public void setUnreachedCount(int unreachedCount) {
        this.unreachedCount = unreachedCount;
    }
}
