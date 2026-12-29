package com.bms.processing.entity;

import com.bms.processing.model.EscalationChannel;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.RouteTargetType;
import jakarta.persistence.Column;
import jakarta.persistence.Convert;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

/**
 * If a notification of this category and at least this severity has not been acknowledged by anyone after N minutes,
 * also tell these people. An escalation is a separate record (NotificationEscalationEntity); it never rewrites the
 * original notification and it is not a task.
 */
@Entity
@Table(name = "notification_escalation_rule")
public class EscalationRuleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private NotificationCategory category;

    @Convert(converter = NotificationSeverityConverter.class)
    @Column(name = "min_severity", nullable = false, length = 10)
    private NotificationSeverity minSeverity = NotificationSeverity.HIGH;

    @Column(name = "after_minutes", nullable = false)
    private int afterMinutes = 60;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type", nullable = false, length = 15)
    private RouteTargetType targetType = RouteTargetType.ROLE;

    @Column(name = "target_value", length = 100)
    private String targetValue;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private EscalationChannel channel = EscalationChannel.BOTH;

    @Column(nullable = false)
    private boolean enabled = true;

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public NotificationCategory getCategory() {
        return category;
    }

    public void setCategory(NotificationCategory category) {
        this.category = category;
    }

    public NotificationSeverity getMinSeverity() {
        return minSeverity;
    }

    public void setMinSeverity(NotificationSeverity minSeverity) {
        this.minSeverity = minSeverity;
    }

    public int getAfterMinutes() {
        return afterMinutes;
    }

    public void setAfterMinutes(int afterMinutes) {
        this.afterMinutes = afterMinutes;
    }

    public RouteTargetType getTargetType() {
        return targetType;
    }

    public void setTargetType(RouteTargetType targetType) {
        this.targetType = targetType;
    }

    public String getTargetValue() {
        return targetValue;
    }

    public void setTargetValue(String targetValue) {
        this.targetValue = targetValue;
    }

    public EscalationChannel getChannel() {
        return channel;
    }

    public void setChannel(EscalationChannel channel) {
        this.channel = channel;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
