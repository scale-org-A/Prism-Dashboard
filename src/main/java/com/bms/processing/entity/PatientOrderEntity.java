package com.bms.processing.entity;

import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.OrderType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Index;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.time.LocalDate;

/**
 * A request from BMS for a patient's data (a CD, or downloadable ZIP files) that Prism fulfils. Prism's clock runs from the
 * moment the order is eligible until it reaches READY_FOR_BMS; BMS completes it separately.
 *
 * The free-text fields (request details, delivery information, shipment notes, reasons) can contain personal data: they are
 * shown to authorized people in the order and never copied into notifications, audit text or logs.
 *
 * Users are identified by their stable Keycloak subject; the names are copies for display and history.
 */
@Entity
@Table(name = "patient_order", indexes = {
        @Index(name = "idx_patient_order_case", columnList = "case_record_id"),
        @Index(name = "idx_patient_order_status_due", columnList = "status, due_at")
})
public class PatientOrderEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    /** Optimistic lock: two people acting on one order cannot silently overwrite each other. */
    @Version
    private long version;

    @Column(name = "case_record_id", nullable = false)
    private Long caseRecordId;

    @Column(name = "site_name")
    private String siteName;

    @Enumerated(EnumType.STRING)
    @Column(name = "order_type", nullable = false, length = 10)
    private OrderType orderType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private OrderStatus status = OrderStatus.REQUESTED;

    @Column(name = "requested_by_user_id", length = 100)
    private String requestedByUserId;

    @Column(name = "requested_by_name", nullable = false)
    private String requestedByName;

    @Column(name = "requested_at", nullable = false)
    private Instant requestedAt;

    @Column(name = "request_details", columnDefinition = "TEXT")
    private String requestDetails;

    @Column(name = "delivery_info", columnDefinition = "TEXT")
    private String deliveryInfo;

    /** When Prism must have the order ready: 6 PM Central at the end of the next eligible business day. */
    @Column(name = "due_at")
    private Instant dueAt;

    /** When Prism's clock started: the request time, or the next opening if it arrived outside operating hours. */
    @Column(name = "eligible_at")
    private Instant eligibleAt;

    @Column(name = "claimed_by_user_id", length = 100)
    private String claimedByUserId;

    @Column(name = "claimed_by_name")
    private String claimedByName;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "blocked_reason", length = 500)
    private String blockedReason;

    @Column(name = "blocked_at")
    private Instant blockedAt;

    @Column(name = "ready_at")
    private Instant readyAt;

    @Column(name = "ready_by_user_id", length = 100)
    private String readyByUserId;

    @Column(name = "ready_by_name")
    private String readyByName;

    @Column(name = "completed_at")
    private Instant completedAt;

    @Column(name = "completed_by_user_id", length = 100)
    private String completedByUserId;

    @Column(name = "completed_by_name")
    private String completedByName;

    @Column(name = "cancelled_at")
    private Instant cancelledAt;

    @Column(name = "cancelled_by_user_id", length = 100)
    private String cancelledByUserId;

    @Column(name = "cancelled_by_name")
    private String cancelledByName;

    @Column(name = "cancel_reason", length = 500)
    private String cancelReason;

    @Column(length = 100)
    private String carrier;

    @Column(name = "tracking_number", length = 100)
    private String trackingNumber;

    @Column(name = "shipped_on")
    private LocalDate shippedOn;

    @Column(name = "shipment_notes", columnDefinition = "TEXT")
    private String shipmentNotes;

    @Column(name = "fulfilment_task_id")
    private Long fulfilmentTaskId;

    @Column(name = "review_task_id")
    private Long reviewTaskId;

    /** Prism met its deadline when the order reached READY_FOR_BMS on or before it. Null until then. */
    public Boolean prismMetDeadline() {
        return readyAt == null || dueAt == null ? null : !readyAt.isAfter(dueAt);
    }

    /** Past Prism's deadline while Prism still has work to do and is not blocked. */
    public boolean isOverdue(Instant now) {
        return (status == OrderStatus.REQUESTED || status == OrderStatus.IN_PROGRESS) && dueAt != null && now.isAfter(dueAt);
    }

    public Long getId() {
        return id;
    }

    public long getVersion() {
        return version;
    }

    public Long getCaseRecordId() {
        return caseRecordId;
    }

    public void setCaseRecordId(Long caseRecordId) {
        this.caseRecordId = caseRecordId;
    }

    public String getSiteName() {
        return siteName;
    }

    public void setSiteName(String siteName) {
        this.siteName = siteName;
    }

    public OrderType getOrderType() {
        return orderType;
    }

    public void setOrderType(OrderType orderType) {
        this.orderType = orderType;
    }

    public OrderStatus getStatus() {
        return status;
    }

    public void setStatus(OrderStatus status) {
        this.status = status;
    }

    public String getRequestedByUserId() {
        return requestedByUserId;
    }

    public void setRequestedByUserId(String requestedByUserId) {
        this.requestedByUserId = requestedByUserId;
    }

    public String getRequestedByName() {
        return requestedByName;
    }

    public void setRequestedByName(String requestedByName) {
        this.requestedByName = requestedByName;
    }

    public Instant getRequestedAt() {
        return requestedAt;
    }

    public void setRequestedAt(Instant requestedAt) {
        this.requestedAt = requestedAt;
    }

    public String getRequestDetails() {
        return requestDetails;
    }

    public void setRequestDetails(String requestDetails) {
        this.requestDetails = requestDetails;
    }

    public String getDeliveryInfo() {
        return deliveryInfo;
    }

    public void setDeliveryInfo(String deliveryInfo) {
        this.deliveryInfo = deliveryInfo;
    }

    public Instant getDueAt() {
        return dueAt;
    }

    public void setDueAt(Instant dueAt) {
        this.dueAt = dueAt;
    }

    public Instant getEligibleAt() {
        return eligibleAt;
    }

    public void setEligibleAt(Instant eligibleAt) {
        this.eligibleAt = eligibleAt;
    }

    public String getClaimedByUserId() {
        return claimedByUserId;
    }

    public void setClaimedByUserId(String claimedByUserId) {
        this.claimedByUserId = claimedByUserId;
    }

    public String getClaimedByName() {
        return claimedByName;
    }

    public void setClaimedByName(String claimedByName) {
        this.claimedByName = claimedByName;
    }

    public Instant getClaimedAt() {
        return claimedAt;
    }

    public void setClaimedAt(Instant claimedAt) {
        this.claimedAt = claimedAt;
    }

    public String getBlockedReason() {
        return blockedReason;
    }

    public void setBlockedReason(String blockedReason) {
        this.blockedReason = blockedReason;
    }

    public Instant getBlockedAt() {
        return blockedAt;
    }

    public void setBlockedAt(Instant blockedAt) {
        this.blockedAt = blockedAt;
    }

    public Instant getReadyAt() {
        return readyAt;
    }

    public void setReadyAt(Instant readyAt) {
        this.readyAt = readyAt;
    }

    public String getReadyByUserId() {
        return readyByUserId;
    }

    public void setReadyByUserId(String readyByUserId) {
        this.readyByUserId = readyByUserId;
    }

    public String getReadyByName() {
        return readyByName;
    }

    public void setReadyByName(String readyByName) {
        this.readyByName = readyByName;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }

    public void setCompletedAt(Instant completedAt) {
        this.completedAt = completedAt;
    }

    public String getCompletedByUserId() {
        return completedByUserId;
    }

    public void setCompletedByUserId(String completedByUserId) {
        this.completedByUserId = completedByUserId;
    }

    public String getCompletedByName() {
        return completedByName;
    }

    public void setCompletedByName(String completedByName) {
        this.completedByName = completedByName;
    }

    public Instant getCancelledAt() {
        return cancelledAt;
    }

    public void setCancelledAt(Instant cancelledAt) {
        this.cancelledAt = cancelledAt;
    }

    public String getCancelledByUserId() {
        return cancelledByUserId;
    }

    public void setCancelledByUserId(String cancelledByUserId) {
        this.cancelledByUserId = cancelledByUserId;
    }

    public String getCancelledByName() {
        return cancelledByName;
    }

    public void setCancelledByName(String cancelledByName) {
        this.cancelledByName = cancelledByName;
    }

    public String getCancelReason() {
        return cancelReason;
    }

    public void setCancelReason(String cancelReason) {
        this.cancelReason = cancelReason;
    }

    public String getCarrier() {
        return carrier;
    }

    public void setCarrier(String carrier) {
        this.carrier = carrier;
    }

    public String getTrackingNumber() {
        return trackingNumber;
    }

    public void setTrackingNumber(String trackingNumber) {
        this.trackingNumber = trackingNumber;
    }

    public LocalDate getShippedOn() {
        return shippedOn;
    }

    public void setShippedOn(LocalDate shippedOn) {
        this.shippedOn = shippedOn;
    }

    public String getShipmentNotes() {
        return shipmentNotes;
    }

    public void setShipmentNotes(String shipmentNotes) {
        this.shipmentNotes = shipmentNotes;
    }

    public Long getFulfilmentTaskId() {
        return fulfilmentTaskId;
    }

    public void setFulfilmentTaskId(Long fulfilmentTaskId) {
        this.fulfilmentTaskId = fulfilmentTaskId;
    }

    public Long getReviewTaskId() {
        return reviewTaskId;
    }

    public void setReviewTaskId(Long reviewTaskId) {
        this.reviewTaskId = reviewTaskId;
    }
}
