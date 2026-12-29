package com.bms.processing.entity;

import com.bms.processing.model.OrderFileKind;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;

import java.time.Instant;

/**
 * Says that a patient file (an ordinary row in the existing secure storage) is the raw or the processed ZIP of an order.
 * {@code purgedAt} is set when the retention policy removed the file; the row stays as the record that it existed.
 */
@Entity
@Table(name = "patient_order_file", indexes = {
        @Index(name = "idx_patient_order_file_order", columnList = "order_id"),
        @Index(name = "idx_patient_order_file_patient_file", columnList = "patient_file_id")
})
public class PatientOrderFileEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "order_id", nullable = false)
    private Long orderId;

    @Column(name = "patient_file_id", nullable = false)
    private Long patientFileId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private OrderFileKind kind;

    @Column(name = "uploaded_by")
    private String uploadedBy;

    @Column(name = "uploaded_at", nullable = false)
    private Instant uploadedAt;

    @Column(name = "purged_at")
    private Instant purgedAt;

    public Long getId() {
        return id;
    }

    public Long getOrderId() {
        return orderId;
    }

    public void setOrderId(Long orderId) {
        this.orderId = orderId;
    }

    public Long getPatientFileId() {
        return patientFileId;
    }

    public void setPatientFileId(Long patientFileId) {
        this.patientFileId = patientFileId;
    }

    public OrderFileKind getKind() {
        return kind;
    }

    public void setKind(OrderFileKind kind) {
        this.kind = kind;
    }

    public String getUploadedBy() {
        return uploadedBy;
    }

    public void setUploadedBy(String uploadedBy) {
        this.uploadedBy = uploadedBy;
    }

    public Instant getUploadedAt() {
        return uploadedAt;
    }

    public void setUploadedAt(Instant uploadedAt) {
        this.uploadedAt = uploadedAt;
    }

    public Instant getPurgedAt() {
        return purgedAt;
    }

    public void setPurgedAt(Instant purgedAt) {
        this.purgedAt = purgedAt;
    }
}
