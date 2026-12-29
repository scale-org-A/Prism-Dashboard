package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Tunable rules for matching a discovered study to a case. {@code endpointId = null} is the default rule set; a row
 * for a specific endpoint overrides it. When no row exists the built-in defaults of {@code MatchingRules} apply.
 *
 * Weights add up to a confidence score; {@code autoThreshold} is the score at which a lone, conflict-free candidate
 * is reported as MATCHED. Nothing here ever links a study without a person confirming it.
 */
@Entity
@Table(name = "study_matching_rule")
public class StudyMatchingRuleEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "endpoint_id")
    private Long endpointId;

    @Column(name = "weight_patient_id", nullable = false)
    private int weightPatientId = 40;

    @Column(name = "weight_accession", nullable = false)
    private int weightAccession = 30;

    @Column(name = "weight_birth_date", nullable = false)
    private int weightBirthDate = 10;

    @Column(name = "weight_name", nullable = false)
    private int weightName = 10;

    @Column(name = "weight_sex", nullable = false)
    private int weightSex = 2;

    @Column(name = "weight_study_date", nullable = false)
    private int weightStudyDate = 8;

    @Column(name = "weight_site", nullable = false)
    private int weightSite = 0;

    /** Score at which a single conflict-free candidate counts as a match. */
    @Column(name = "auto_threshold", nullable = false)
    private int autoThreshold = 60;

    /** Score below which a candidate is ignored; between this and the auto threshold it needs review. */
    @Column(name = "review_threshold", nullable = false)
    private int reviewThreshold = 30;

    /** The best candidate must beat the runner-up by this much, otherwise staff decide. */
    @Column(name = "margin", nullable = false)
    private int margin = 15;

    /** Days either side of the case's scan date that still count as "the expected study date". */
    @Column(name = "date_window_days", nullable = false)
    private int dateWindowDays = 14;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    public Long getId() {
        return id;
    }

    public Long getEndpointId() {
        return endpointId;
    }

    public void setEndpointId(Long endpointId) {
        this.endpointId = endpointId;
    }

    public int getWeightPatientId() {
        return weightPatientId;
    }

    public void setWeightPatientId(int weightPatientId) {
        this.weightPatientId = weightPatientId;
    }

    public int getWeightAccession() {
        return weightAccession;
    }

    public void setWeightAccession(int weightAccession) {
        this.weightAccession = weightAccession;
    }

    public int getWeightBirthDate() {
        return weightBirthDate;
    }

    public void setWeightBirthDate(int weightBirthDate) {
        this.weightBirthDate = weightBirthDate;
    }

    public int getWeightName() {
        return weightName;
    }

    public void setWeightName(int weightName) {
        this.weightName = weightName;
    }

    public int getWeightSex() {
        return weightSex;
    }

    public void setWeightSex(int weightSex) {
        this.weightSex = weightSex;
    }

    public int getWeightStudyDate() {
        return weightStudyDate;
    }

    public void setWeightStudyDate(int weightStudyDate) {
        this.weightStudyDate = weightStudyDate;
    }

    public int getWeightSite() {
        return weightSite;
    }

    public void setWeightSite(int weightSite) {
        this.weightSite = weightSite;
    }

    public int getAutoThreshold() {
        return autoThreshold;
    }

    public void setAutoThreshold(int autoThreshold) {
        this.autoThreshold = autoThreshold;
    }

    public int getReviewThreshold() {
        return reviewThreshold;
    }

    public void setReviewThreshold(int reviewThreshold) {
        this.reviewThreshold = reviewThreshold;
    }

    public int getMargin() {
        return margin;
    }

    public void setMargin(int margin) {
        this.margin = margin;
    }

    public int getDateWindowDays() {
        return dateWindowDays;
    }

    public void setDateWindowDays(int dateWindowDays) {
        this.dateWindowDays = dateWindowDays;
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
