package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;

/** Record that a rule fired for a notification, so it fires at most once per (notification, rule). */
@Entity
@Table(name = "notification_escalation",
        uniqueConstraints = @UniqueConstraint(name = "uk_notification_escalation", columnNames = {"notification_id", "rule_id"}))
public class NotificationEscalationEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "notification_id", nullable = false)
    private Long notificationId;

    @Column(name = "rule_id", nullable = false)
    private Long ruleId;

    @Column(name = "escalated_at", nullable = false)
    private Instant escalatedAt;

    /** How many people were additionally told. */
    @Column(name = "recipient_count", nullable = false)
    private int recipientCount;

    public Long getId() {
        return id;
    }

    public Long getNotificationId() {
        return notificationId;
    }

    public void setNotificationId(Long notificationId) {
        this.notificationId = notificationId;
    }

    public Long getRuleId() {
        return ruleId;
    }

    public void setRuleId(Long ruleId) {
        this.ruleId = ruleId;
    }

    public Instant getEscalatedAt() {
        return escalatedAt;
    }

    public void setEscalatedAt(Instant escalatedAt) {
        this.escalatedAt = escalatedAt;
    }

    public int getRecipientCount() {
        return recipientCount;
    }

    public void setRecipientCount(int recipientCount) {
        this.recipientCount = recipientCount;
    }
}
