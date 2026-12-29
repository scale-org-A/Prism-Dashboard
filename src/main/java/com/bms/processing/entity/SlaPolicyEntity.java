package com.bms.processing.entity;

import com.bms.processing.model.ClockMode;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.Vendor;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * A target duration for one workflow stage. {@code organization} and {@code siteName} narrow where it applies (both
 * null = global); {@code vendor} is used only by THIRD_PARTY targets. When several policies fit a case the most specific
 * wins: site beats organization beats global. No policy means no deadline is judged, never a made-up default.
 */
@Entity
@Table(name = "sla_policy")
public class SlaPolicyEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    @Column(nullable = false)
    private boolean enabled = true;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 15)
    private SlaStage stage;

    @Enumerated(EnumType.STRING)
    @Column(length = 15)
    private Vendor vendor;

    @Column(name = "site_name")
    private String siteName;

    /** Matches the case's owner group (organization, for example BMS or PRISM). */
    @Column(length = 100)
    private String organization;

    @Column(name = "target_minutes", nullable = false)
    private int targetMinutes;

    /** The deadline counts as "approaching" from this percentage of the target. */
    @Column(name = "warning_percent", nullable = false)
    private int warningPercent = 80;

    @Enumerated(EnumType.STRING)
    @Column(name = "clock_mode", nullable = false, length = 10)
    private ClockMode clockMode = ClockMode.CALENDAR;

    @Column(name = "calendar_id")
    private Long calendarId;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    /** How specific this policy is: site 2, organization 1. */
    public int specificity() {
        return (siteName != null && !siteName.isBlank() ? 2 : 0) + (organization != null && !organization.isBlank() ? 1 : 0);
    }

    public boolean isGlobal() {
        return specificity() == 0;
    }

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public SlaStage getStage() {
        return stage;
    }

    public void setStage(SlaStage stage) {
        this.stage = stage;
    }

    public Vendor getVendor() {
        return vendor;
    }

    public void setVendor(Vendor vendor) {
        this.vendor = vendor;
    }

    public String getSiteName() {
        return siteName;
    }

    public void setSiteName(String siteName) {
        this.siteName = siteName;
    }

    public String getOrganization() {
        return organization;
    }

    public void setOrganization(String organization) {
        this.organization = organization;
    }

    public int getTargetMinutes() {
        return targetMinutes;
    }

    public void setTargetMinutes(int targetMinutes) {
        this.targetMinutes = targetMinutes;
    }

    public int getWarningPercent() {
        return warningPercent;
    }

    public void setWarningPercent(int warningPercent) {
        this.warningPercent = warningPercent;
    }

    public ClockMode getClockMode() {
        return clockMode;
    }

    public void setClockMode(ClockMode clockMode) {
        this.clockMode = clockMode;
    }

    public Long getCalendarId() {
        return calendarId;
    }

    public void setCalendarId(Long calendarId) {
        this.calendarId = calendarId;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public void setUpdatedAt(Instant updatedAt) {
        this.updatedAt = updatedAt;
    }

    public String getUpdatedBy() {
        return updatedBy;
    }

    public void setUpdatedBy(String updatedBy) {
        this.updatedBy = updatedBy;
    }
}
