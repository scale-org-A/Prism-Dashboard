package com.bms.processing.entity;

import com.bms.processing.model.HealthStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** One check of one component. The message is a fixed, safe text; only the exception's type is kept, never its message. */
@Entity
@Table(name = "health_check_result")
public class HealthCheckResultEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "component_id", nullable = false)
    private Long componentId;

    @Column(name = "checked_at", nullable = false)
    private Instant checkedAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private HealthStatus status;

    @Column(name = "latency_ms")
    private Long latencyMs;

    @Column(length = 255)
    private String message;

    @Column(name = "error_type", length = 200)
    private String errorType;

    public Long getId() { return id; }

    public Long getComponentId() { return componentId; }

    public void setComponentId(Long componentId) { this.componentId = componentId; }

    public Instant getCheckedAt() { return checkedAt; }

    public void setCheckedAt(Instant checkedAt) { this.checkedAt = checkedAt; }

    public HealthStatus getStatus() { return status; }

    public void setStatus(HealthStatus status) { this.status = status; }

    public Long getLatencyMs() { return latencyMs; }

    public void setLatencyMs(Long latencyMs) { this.latencyMs = latencyMs; }

    public String getMessage() { return message; }

    public void setMessage(String message) { this.message = message; }

    public String getErrorType() { return errorType; }

    public void setErrorType(String errorType) { this.errorType = errorType; }
}
