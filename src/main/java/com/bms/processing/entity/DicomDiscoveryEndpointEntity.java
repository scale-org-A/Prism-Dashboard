package com.bms.processing.entity;

import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.QidoAuthType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;

/**
 * Settings for finding new studies in one archive. Discovery is read-only (QIDO-RS GET and C-FIND) and every
 * endpoint starts disabled. No secret is stored here: {@link #qidoCredentialEnv} is the NAME of an environment
 * variable that holds the credential.
 */
@Entity
@Table(name = "dicom_discovery_endpoint")
public class DicomDiscoveryEndpointEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    /** The existing DICOM configuration (host, AE titles) used for C-FIND. */
    @Column(name = "dicom_config_id")
    private Long dicomConfigId;

    /** Site the archive serves; supporting evidence for matching and the key for site-level health. */
    @Column(name = "site_name")
    private String siteName;

    @Column(nullable = false)
    private boolean enabled = false;

    /** 10162026 Phase 2.1: create an Upcoming case for a study no case accounts for (default on; the endpoint itself is off until enabled). */
    @Column(name = "auto_create_cases", nullable = false)
    private boolean autoCreateCases = true;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private DiscoveryMethod method = DiscoveryMethod.QIDO_ONLY;

    @Column(name = "qido_base_url", length = 500)
    private String qidoBaseUrl;

    @Enumerated(EnumType.STRING)
    @Column(name = "qido_auth_type", nullable = false, length = 10)
    private QidoAuthType qidoAuthType = QidoAuthType.NONE;

    /** Name (never the value) of the environment variable holding the credential. */
    @Column(name = "qido_credential_env", length = 100)
    private String qidoCredentialEnv;

    @Column(name = "poll_interval_seconds", nullable = false)
    private int pollIntervalSeconds = 300;

    /** Days back to look on the first run. */
    @Column(name = "lookback_days", nullable = false)
    private int lookbackDays = 2;

    /** Longest gap, in days, that a catch-up after an outage will cover. */
    @Column(name = "max_catchup_days", nullable = false)
    private int maxCatchupDays = 14;

    @Column(name = "page_size", nullable = false)
    private int pageSize = 100;

    @Column(name = "max_pages_per_cycle", nullable = false)
    private int maxPagesPerCycle = 20;

    @Column(name = "quiet_period_seconds", nullable = false)
    private int quietPeriodSeconds = 600;

    @Column(name = "required_stable_polls", nullable = false)
    private int requiredStablePolls = 2;

    /** A study that is still changing after this long is reported as an incomplete transfer. */
    @Column(name = "max_stabilization_hours", nullable = false)
    private int maxStabilizationHours = 24;

    @Column(name = "request_timeout_seconds", nullable = false)
    private int requestTimeoutSeconds = 20;

    /** Optional modality filter such as {@code MR}; blank means all. */
    @Column(name = "modality_filter", length = 50)
    private String modalityFilter;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "last_success_at")
    private Instant lastSuccessAt;

    @Column(name = "last_error_type", length = 200)
    private String lastErrorType;

    /** "QIDO" or "CFIND": which method answered the last successful poll. */
    @Column(name = "last_method_used", length = 20)
    private String lastMethodUsed;

    @Column(name = "consecutive_failures", nullable = false)
    private int consecutiveFailures = 0;

    @Column(name = "next_poll_at")
    private Instant nextPollAt;

    /** Every study date up to and including this one has been fully listed (not truncated, no failure). */
    @Column(name = "checkpoint_date")
    private LocalDate checkpointDate;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at")
    private Instant updatedAt;

    @Column(name = "updated_by")
    private String updatedBy;

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public Long getDicomConfigId() {
        return dicomConfigId;
    }

    public void setDicomConfigId(Long dicomConfigId) {
        this.dicomConfigId = dicomConfigId;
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

    public DiscoveryMethod getMethod() {
        return method;
    }

    public void setMethod(DiscoveryMethod method) {
        this.method = method;
    }

    public String getQidoBaseUrl() {
        return qidoBaseUrl;
    }

    public void setQidoBaseUrl(String qidoBaseUrl) {
        this.qidoBaseUrl = qidoBaseUrl;
    }

    public QidoAuthType getQidoAuthType() {
        return qidoAuthType;
    }

    public void setQidoAuthType(QidoAuthType qidoAuthType) {
        this.qidoAuthType = qidoAuthType;
    }

    public String getQidoCredentialEnv() {
        return qidoCredentialEnv;
    }

    public void setQidoCredentialEnv(String qidoCredentialEnv) {
        this.qidoCredentialEnv = qidoCredentialEnv;
    }

    public int getPollIntervalSeconds() {
        return pollIntervalSeconds;
    }

    public void setPollIntervalSeconds(int pollIntervalSeconds) {
        this.pollIntervalSeconds = pollIntervalSeconds;
    }

    public int getLookbackDays() {
        return lookbackDays;
    }

    public void setLookbackDays(int lookbackDays) {
        this.lookbackDays = lookbackDays;
    }

    public int getMaxCatchupDays() {
        return maxCatchupDays;
    }

    public void setMaxCatchupDays(int maxCatchupDays) {
        this.maxCatchupDays = maxCatchupDays;
    }

    public int getPageSize() {
        return pageSize;
    }

    public void setPageSize(int pageSize) {
        this.pageSize = pageSize;
    }

    public int getMaxPagesPerCycle() {
        return maxPagesPerCycle;
    }

    public void setMaxPagesPerCycle(int maxPagesPerCycle) {
        this.maxPagesPerCycle = maxPagesPerCycle;
    }

    public int getQuietPeriodSeconds() {
        return quietPeriodSeconds;
    }

    public void setQuietPeriodSeconds(int quietPeriodSeconds) {
        this.quietPeriodSeconds = quietPeriodSeconds;
    }

    public int getRequiredStablePolls() {
        return requiredStablePolls;
    }

    public void setRequiredStablePolls(int requiredStablePolls) {
        this.requiredStablePolls = requiredStablePolls;
    }

    public int getMaxStabilizationHours() {
        return maxStabilizationHours;
    }

    public void setMaxStabilizationHours(int maxStabilizationHours) {
        this.maxStabilizationHours = maxStabilizationHours;
    }

    public int getRequestTimeoutSeconds() {
        return requestTimeoutSeconds;
    }

    public void setRequestTimeoutSeconds(int requestTimeoutSeconds) {
        this.requestTimeoutSeconds = requestTimeoutSeconds;
    }

    public String getModalityFilter() {
        return modalityFilter;
    }

    public void setModalityFilter(String modalityFilter) {
        this.modalityFilter = modalityFilter;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public void setLastAttemptAt(Instant lastAttemptAt) {
        this.lastAttemptAt = lastAttemptAt;
    }

    public Instant getLastSuccessAt() {
        return lastSuccessAt;
    }

    public void setLastSuccessAt(Instant lastSuccessAt) {
        this.lastSuccessAt = lastSuccessAt;
    }

    public String getLastErrorType() {
        return lastErrorType;
    }

    public void setLastErrorType(String lastErrorType) {
        this.lastErrorType = lastErrorType;
    }

    public String getLastMethodUsed() {
        return lastMethodUsed;
    }

    public void setLastMethodUsed(String lastMethodUsed) {
        this.lastMethodUsed = lastMethodUsed;
    }

    public int getConsecutiveFailures() {
        return consecutiveFailures;
    }

    public void setConsecutiveFailures(int consecutiveFailures) {
        this.consecutiveFailures = consecutiveFailures;
    }

    public Instant getNextPollAt() {
        return nextPollAt;
    }

    public void setNextPollAt(Instant nextPollAt) {
        this.nextPollAt = nextPollAt;
    }

    public LocalDate getCheckpointDate() {
        return checkpointDate;
    }

    public void setCheckpointDate(LocalDate checkpointDate) {
        this.checkpointDate = checkpointDate;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public void setCreatedAt(Instant createdAt) {
        this.createdAt = createdAt;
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

    /** Whether a study no case accounts for may become a new Upcoming case (poller only; staff can always create one). */
    public boolean isAutoCreateCases() {
        return autoCreateCases;
    }

    public void setAutoCreateCases(boolean autoCreateCases) {
        this.autoCreateCases = autoCreateCases;
    }
}
