package com.bms.processing.entity;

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
 * Who receives notifications of a category: one row per target. A category with NO rows uses the built-in defaults of
 * DefaultRoutes; adding any row for a category replaces the defaults for that category.
 */
@Entity
@Table(name = "notification_route")
public class NotificationRouteEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private NotificationCategory category;

    @Enumerated(EnumType.STRING)
    @Column(name = "target_type", nullable = false, length = 15)
    private RouteTargetType targetType;

    /** Role name, group name or Keycloak subject; empty for CASE_OWNER and TASK_ASSIGNEE. */
    @Column(name = "target_value", length = 100)
    private String targetValue;

    @Convert(converter = NotificationSeverityConverter.class)
    @Column(name = "min_severity", nullable = false, length = 10)
    private NotificationSeverity minSeverity = NotificationSeverity.INFO;

    /** When set, applies only to notifications about this site. */
    @Column(name = "site_name")
    private String siteName;

    @Column(nullable = false)
    private boolean enabled = true;

    public Long getId() {
        return id;
    }

    public NotificationCategory getCategory() {
        return category;
    }

    public void setCategory(NotificationCategory category) {
        this.category = category;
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

    public NotificationSeverity getMinSeverity() {
        return minSeverity;
    }

    public void setMinSeverity(NotificationSeverity minSeverity) {
        this.minSeverity = minSeverity;
    }

    public String getSiteName() {
        return siteName;
    }

    public void setSiteName(String siteName) {
        this.siteName = siteName;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }
}
