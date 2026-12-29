package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Which series a study of a certain kind must contain. A rule applies to a study when its site, modality and study
 * description pattern (each optional, empty means "any") fit; the most specific applicable rule is the one used. The
 * requirements are separate rows ({@link ProtocolRequirementEntity}). {@code version} grows with every change so a stored
 * result says which version of the rule produced it.
 */
@Entity
@Table(name = "protocol_rule")
public class ProtocolRuleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 120)
    private String name;

    @Column(nullable = false)
    private boolean enabled = true;

    @Column(name = "site_name", length = 255)
    private String siteName;

    @Column(length = 16)
    private String modality;

    /** Stands for the exam type: cases carry no exam type of their own, the archive's study description does. */
    @Column(name = "study_description_pattern", length = 200)
    private String studyDescriptionPattern;

    @Column(name = "min_series")
    private Integer minSeries;

    @Column(name = "max_series")
    private Integer maxSeries;

    @Column(name = "flag_unexpected", nullable = false)
    private boolean flagUnexpected;

    @Column(nullable = false)
    private int version = 1;

    @Column(name = "created_by", length = 100)
    private String createdBy;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_by", length = 100)
    private String updatedBy;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    public Long getId() { return id; }

    public String getName() { return name; }

    public void setName(String name) { this.name = name; }

    public boolean isEnabled() { return enabled; }

    public void setEnabled(boolean enabled) { this.enabled = enabled; }

    public String getSiteName() { return siteName; }

    public void setSiteName(String siteName) { this.siteName = siteName; }

    public String getModality() { return modality; }

    public void setModality(String modality) { this.modality = modality; }

    public String getStudyDescriptionPattern() { return studyDescriptionPattern; }

    public void setStudyDescriptionPattern(String studyDescriptionPattern) { this.studyDescriptionPattern = studyDescriptionPattern; }

    public Integer getMinSeries() { return minSeries; }

    public void setMinSeries(Integer minSeries) { this.minSeries = minSeries; }

    public Integer getMaxSeries() { return maxSeries; }

    public void setMaxSeries(Integer maxSeries) { this.maxSeries = maxSeries; }

    public boolean isFlagUnexpected() { return flagUnexpected; }

    public void setFlagUnexpected(boolean flagUnexpected) { this.flagUnexpected = flagUnexpected; }

    public int getVersion() { return version; }

    public void setVersion(int version) { this.version = version; }

    public String getCreatedBy() { return createdBy; }

    public void setCreatedBy(String createdBy) { this.createdBy = createdBy; }

    public Instant getCreatedAt() { return createdAt; }

    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }

    public String getUpdatedBy() { return updatedBy; }

    public void setUpdatedBy(String updatedBy) { this.updatedBy = updatedBy; }

    public Instant getUpdatedAt() { return updatedAt; }

    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}
