package com.bms.processing.service.order;

import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderEventEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.OrderType;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.PatientOrderEventRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.order.OrderEvents.Kind;
import com.bms.processing.service.order.OrderEvents.OrderChanged;
import com.bms.processing.service.sla.PrismBusinessCalendar;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Patient orders: BMS asks for a CD or for download links, Prism prepares it, BMS completes it.
 *
 * <pre>
 * REQUESTED -> IN_PROGRESS (a Prism user claims it) -> READY_FOR_BMS (Prism submits) -> COMPLETED (BMS)
 *      \             \-> BLOCKED (reason) -> back to where it was
 *       \-> CANCELLED (reason; from any state before COMPLETED)
 * </pre>
 *
 * Prism's deadline is fixed when the order is placed (see {@link PrismBusinessCalendar#dueByEndOfNextBusinessDay}) and its
 * clock stops at READY_FOR_BMS. Every state change is made in one transaction together with the order's history, its
 * generated tasks and its audit line, so the order, its tasks and its history can never disagree. Files are handled by
 * {@link OrderFileService}, which links them to the order in its own transaction before this service looks at them.
 *
 * Free text (request details, delivery information, reasons) is kept on the order only: it never goes into audit text,
 * notifications or logs. Roles are checked here, in the service layer, and who may act on a given order is checked again
 * against the order (the holder, the requester, an administrator).
 */
@Service
public class PatientOrderService {

    public static final int MAX_TEXT = 2000;
    public static final int MAX_REASON = 500;
    static final int MIN_REASON = 3;

    private final PatientOrderRepository orders;
    private final PatientOrderEventRepository history;
    private final PatientOrderFileRepository orderFiles;
    private final CaseRecordRepository cases;
    private final CaseRecordService caseRecordService;
    private final OrderTasks orderTasks;
    private final OrderShareRevoker shareRevoker;
    private final CurrentUserService currentUser;
    private final AuditEventService audit;
    private final ApplicationEventPublisher publisher;
    private final Clock clock;

    public PatientOrderService(
            PatientOrderRepository orders,
            PatientOrderEventRepository history,
            PatientOrderFileRepository orderFiles,
            CaseRecordRepository cases,
            CaseRecordService caseRecordService,
            OrderTasks orderTasks,
            OrderShareRevoker shareRevoker,
            CurrentUserService currentUser,
            AuditEventService audit,
            ApplicationEventPublisher publisher,
            Clock clock
    ) {
        this.orders = orders;
        this.history = history;
        this.orderFiles = orderFiles;
        this.cases = cases;
        this.caseRecordService = caseRecordService;
        this.orderTasks = orderTasks;
        this.shareRevoker = shareRevoker;
        this.currentUser = currentUser;
        this.audit = audit;
        this.publisher = publisher;
        this.clock = clock;
    }

    /** What BMS enters when it places an order. */
    public record NewOrder(Long caseId, OrderType type, String requestDetails, String deliveryInfo) {
    }

    /** The shipment of a CD. */
    public record Shipment(String carrier, String trackingNumber, LocalDate shippedOn, String notes) {
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.canViewOrders(authentication)")
    public Optional<PatientOrderEntity> get(Long id) {
        return orders.findById(id);
    }

    @PreAuthorize("@access.canViewOrders(authentication)")
    public List<PatientOrderEntity> forCase(Long caseId) {
        return orders.findByCaseRecordIdOrderByRequestedAtDesc(caseId);
    }

    @PreAuthorize("@access.canViewOrders(authentication)")
    public List<PatientOrderEventEntity> history(Long orderId) {
        return history.findByOrderIdOrderByCreatedAtAscIdAsc(orderId);
    }

    @PreAuthorize("@access.canViewOrders(authentication)")
    public List<PatientOrderFileEntity> files(Long orderId) {
        return orderFiles.findByOrderIdOrderByUploadedAtAscIdAsc(orderId);
    }

    // ------------------------------------------------------------------ placing and completing: BMS

    @Transactional
    @PreAuthorize("@access.canRequestOrders(authentication)")
    public PatientOrderEntity create(NewOrder request) {
        if (request == null || request.type() == null) {
            throw new InvalidWorkflowTransitionException("Choose what to order: a CD or download links.");
        }

        caseRecordService.requireActiveCase(request.caseId());

        String details = clean(request.requestDetails(), MAX_TEXT, "The request details");
        String delivery = clean(request.deliveryInfo(), MAX_TEXT, "The delivery information");

        if (request.type() == OrderType.CD && delivery == null) {
            throw new InvalidWorkflowTransitionException("Say where the CD should be sent.");
        }

        Instant now = clock.instant();
        PatientOrderEntity order = new PatientOrderEntity();

        order.setCaseRecordId(request.caseId());
        order.setSiteName(cases.findById(request.caseId()).map(c -> c.getSiteName()).orElse(null));
        order.setOrderType(request.type());
        order.setStatus(OrderStatus.REQUESTED);
        order.setRequestedByUserId(currentUser.getActorId());
        order.setRequestedByName(currentUser.getUsername());
        order.setRequestedAt(now);
        order.setRequestDetails(details);
        order.setDeliveryInfo(request.type() == OrderType.CD ? delivery : null);
        order.setEligibleAt(PrismBusinessCalendar.nextOpening(now));
        order.setDueAt(PrismBusinessCalendar.dueByEndOfNextBusinessDay(now));

        PatientOrderEntity saved = orders.saveAndFlush(order);

        saved.setFulfilmentTaskId(orderTasks.ensureFulfilment(saved).getId());
        saved = orders.saveAndFlush(saved);

        record(saved, "CREATED", null, OrderStatus.REQUESTED, null);
        audited(saved, "ORDER_CREATED", "Order #" + saved.getId() + " (" + saved.getOrderType().label() + ") requested", true);
        changed(saved, Kind.CREATED);

        return saved;
    }

    /** BMS closes an order that Prism handed over. */
    @Transactional
    @PreAuthorize("@access.canRequestOrders(authentication)")
    public PatientOrderEntity complete(Long id, long expectedVersion) {
        PatientOrderEntity order = require(id, expectedVersion);

        if (order.getStatus() != OrderStatus.READY_FOR_BMS) {
            throw new InvalidWorkflowTransitionException(order.getStatus() == OrderStatus.COMPLETED
                    ? "This order is already completed."
                    : "Only an order that Prism has marked ready for BMS can be completed.");
        }

        OrderStatus before = order.getStatus();

        order.setStatus(OrderStatus.COMPLETED);
        order.setCompletedAt(clock.instant());
        order.setCompletedByUserId(currentUser.getActorId());
        order.setCompletedByName(currentUser.getUsername());

        PatientOrderEntity saved = orders.saveAndFlush(order);

        orderTasks.closeReview(saved, TaskStatus.COMPLETED, currentUser.getUsername());
        record(saved, "COMPLETED", before, OrderStatus.COMPLETED, null);
        audited(saved, "ORDER_COMPLETED", "Order #" + saved.getId() + " completed", true);
        changed(saved, Kind.COMPLETED);

        return saved;
    }

    /**
     * Calls an order off. Allowed until it is completed, by the person who placed it or an administrator, with a reason.
     * Files already uploaded stay until the retention policy removes them; the order stops being deliverable.
     */
    @Transactional
    @PreAuthorize("@access.canCancelOrders(authentication)")
    public PatientOrderEntity cancel(Long id, long expectedVersion, String reason) {
        PatientOrderEntity order = require(id, expectedVersion);

        if (!order.getStatus().isOpen()) {
            throw new InvalidWorkflowTransitionException("This order is already " + order.getStatus().label().toLowerCase() + ".");
        }

        if (!currentUser.isAdmin() && !currentUser.getActorId().equals(order.getRequestedByUserId())) {
            throw new InvalidWorkflowTransitionException("Only the person who placed the order or an administrator can cancel it.");
        }

        String why = requireReason(reason, "Say why the order is cancelled.");
        OrderStatus before = order.getStatus();

        order.setStatus(OrderStatus.CANCELLED);
        order.setCancelledAt(clock.instant());
        order.setCancelledByUserId(currentUser.getActorId());
        order.setCancelledByName(currentUser.getUsername());
        order.setCancelReason(why);
        order.setBlockedReason(null);
        order.setBlockedAt(null);

        PatientOrderEntity saved = orders.saveAndFlush(order);

        orderTasks.closeFulfilment(saved, TaskStatus.CANCELED, currentUser.getUsername());
        orderTasks.closeReview(saved, TaskStatus.CANCELED, currentUser.getUsername());
        // a cancelled order must not stay downloadable through a link that was already sent
        shareRevoker.revokeSharesOf(saved.getId(), saved.getCaseRecordId(), currentUser.getUsername());
        record(saved, "CANCELLED", before, OrderStatus.CANCELLED, why);
        audited(saved, "ORDER_CANCELLED", "Order #" + saved.getId() + " cancelled", true);
        changed(saved, Kind.CANCELLED);

        return saved;
    }

    // ------------------------------------------------------------------ fulfilling: Prism

    @Transactional
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderEntity claim(Long id, long expectedVersion) {
        PatientOrderEntity order = require(id, expectedVersion);

        if (order.getStatus() != OrderStatus.REQUESTED) {
            throw new InvalidWorkflowTransitionException(order.getClaimedByName() != null && order.getStatus().isWithPrism()
                    ? "This order is already held by " + order.getClaimedByName() + "."
                    : "Only a requested order can be assigned.");
        }

        OrderStatus before = order.getStatus();

        order.setStatus(OrderStatus.IN_PROGRESS);
        order.setClaimedByUserId(currentUser.getActorId());
        order.setClaimedByName(currentUser.getUsername());
        order.setClaimedAt(clock.instant());

        PatientOrderEntity saved = orders.saveAndFlush(order);

        orderTasks.syncFulfilment(saved);
        record(saved, "CLAIMED", before, OrderStatus.IN_PROGRESS, null);
        audited(saved, "ORDER_CLAIMED", "Order #" + saved.getId() + " claimed", false);
        changed(saved, Kind.CLAIMED);

        return saved;
    }

    /** The holder (or an administrator) gives an order back so that someone else can claim it. */
    @Transactional
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderEntity release(Long id, long expectedVersion) {
        PatientOrderEntity order = require(id, expectedVersion);

        if (order.getStatus() != OrderStatus.IN_PROGRESS) {
            throw new InvalidWorkflowTransitionException("Only an order that is in progress can be released.");
        }

        requireHolder(order, "release");

        order.setStatus(OrderStatus.REQUESTED);
        order.setClaimedByUserId(null);
        order.setClaimedByName(null);
        order.setClaimedAt(null);

        PatientOrderEntity saved = orders.saveAndFlush(order);

        orderTasks.syncFulfilment(saved);
        record(saved, "RELEASED", OrderStatus.IN_PROGRESS, OrderStatus.REQUESTED, null);
        audited(saved, "ORDER_RELEASED", "Order #" + saved.getId() + " released", false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderEntity block(Long id, long expectedVersion, String reason) {
        PatientOrderEntity order = require(id, expectedVersion);

        if (order.getStatus() != OrderStatus.REQUESTED && order.getStatus() != OrderStatus.IN_PROGRESS) {
            throw new InvalidWorkflowTransitionException("Only an order that Prism is working on can have an issue reported.");
        }

        if (order.getStatus() == OrderStatus.IN_PROGRESS) {
            requireHolder(order, "block");
        }

        String why = requireReason(reason, "Say what the order is waiting for.");
        OrderStatus before = order.getStatus();

        order.setStatus(OrderStatus.BLOCKED);
        order.setBlockedReason(why);
        order.setBlockedAt(clock.instant());

        PatientOrderEntity saved = orders.saveAndFlush(order);

        orderTasks.syncFulfilment(saved);
        record(saved, "BLOCKED", before, OrderStatus.BLOCKED, why);
        audited(saved, "ORDER_BLOCKED", "Order #" + saved.getId() + " blocked", false);
        changed(saved, Kind.BLOCKED);

        return saved;
    }

    /** Lifts a block: back to in progress when someone holds the order, otherwise back to requested. */
    @Transactional
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderEntity unblock(Long id, long expectedVersion) {
        PatientOrderEntity order = require(id, expectedVersion);

        if (order.getStatus() != OrderStatus.BLOCKED) {
            throw new InvalidWorkflowTransitionException("This order has no reported issue.");
        }

        OrderStatus after = order.getClaimedByUserId() != null ? OrderStatus.IN_PROGRESS : OrderStatus.REQUESTED;

        order.setStatus(after);
        order.setBlockedReason(null);
        order.setBlockedAt(null);

        PatientOrderEntity saved = orders.saveAndFlush(order);

        orderTasks.syncFulfilment(saved);
        record(saved, "UNBLOCKED", OrderStatus.BLOCKED, after, null);
        audited(saved, "ORDER_UNBLOCKED", "Order #" + saved.getId() + " unblocked", false);
        changed(saved, Kind.UNBLOCKED);

        return saved;
    }

    /** Records how a CD was sent. Allowed while the holder is working on the order. */
    @Transactional
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderEntity saveShipment(Long id, long expectedVersion, Shipment shipment) {
        PatientOrderEntity order = require(id, expectedVersion);

        requireCd(order);

        if (order.getStatus() != OrderStatus.IN_PROGRESS) {
            throw new InvalidWorkflowTransitionException("Assign the order to yourself before recording its shipment.");
        }

        requireHolder(order, "record the shipment of");

        applyShipment(order, shipment);

        PatientOrderEntity saved = orders.saveAndFlush(order);

        // the carrier and tracking number are not repeated in the history or audit line: they are on the order
        record(saved, "SHIPMENT_RECORDED", OrderStatus.IN_PROGRESS, OrderStatus.IN_PROGRESS, null);
        audited(saved, "ORDER_SHIPMENT", "Order #" + saved.getId() + " shipment recorded", false);

        return saved;
    }

    /**
     * Prism hands the order to BMS. A CD needs its carrier and tracking number; download links need at least one raw and
     * one processed ZIP. Prism's clock stops here.
     */
    @Transactional
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderEntity submitToBms(Long id, long expectedVersion) {
        return submit(id, expectedVersion, null);
    }

    /**
     * 10162026 Submits a CD together with the shipment as it stands in the form. Recording the shipment and handing the order
     * over are one transaction: when anything is refused nothing is saved, and the caller still has what the person typed.
     * (Before, the screen submitted the stored shipment, so a carrier and tracking number that were typed but not saved with
     * the separate button were reported as missing, and the refusal then rebuilt the form empty.)
     */
    @Transactional
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderEntity submitToBms(Long id, long expectedVersion, Shipment shipment) {
        return submit(id, expectedVersion, shipment);
    }

    private PatientOrderEntity submit(Long id, long expectedVersion, Shipment shipment) {
        PatientOrderEntity order = require(id, expectedVersion);

        if (order.getStatus() != OrderStatus.IN_PROGRESS) {
            throw new InvalidWorkflowTransitionException(order.getStatus() == OrderStatus.BLOCKED
                    ? "Resolve the issue before sending the order to BMS."
                    : "Assign the order to yourself before sending it to BMS.");
        }

        requireHolder(order, "send");

        if (shipment != null) {
            requireCd(order);
            applyShipment(order, shipment);
            orders.saveAndFlush(order);
            record(order, "SHIPMENT_RECORDED", OrderStatus.IN_PROGRESS, OrderStatus.IN_PROGRESS, null);
            audited(order, "ORDER_SHIPMENT", "Order #" + order.getId() + " shipment recorded", false);
        }

        if (order.getOrderType() == OrderType.CD) {
            if (order.getCarrier() == null || order.getTrackingNumber() == null) {
                throw new InvalidWorkflowTransitionException("Record the carrier and the tracking number before sending the order to BMS.");
            }
        } else if (orderFiles.countByOrderIdAndKindAndPurgedAtIsNull(order.getId(), OrderFileKind.RAW) < 1
                || orderFiles.countByOrderIdAndKindAndPurgedAtIsNull(order.getId(), OrderFileKind.PROCESSED) < 1) {
            throw new InvalidWorkflowTransitionException("Upload the raw and the processed ZIP before sending the order to BMS.");
        }

        order.setStatus(OrderStatus.READY_FOR_BMS);
        order.setReadyAt(clock.instant());
        order.setReadyByUserId(currentUser.getActorId());
        order.setReadyByName(currentUser.getUsername());

        PatientOrderEntity saved = orders.saveAndFlush(order);

        orderTasks.closeFulfilment(saved, TaskStatus.COMPLETED, currentUser.getUsername());
        saved.setReviewTaskId(orderTasks.ensureReview(saved).getId());
        saved = orders.saveAndFlush(saved);

        record(saved, "READY_FOR_BMS", OrderStatus.IN_PROGRESS, OrderStatus.READY_FOR_BMS, null);
        audited(saved, "ORDER_READY", "Order #" + saved.getId() + " ready for BMS", true);
        changed(saved, Kind.READY_FOR_BMS);

        return saved;
    }

    // ------------------------------------------------------------------ used by the file service

    /** Tells whether the signed-in person may add files to the order right now (Prism, holding it, not finished). */
    void requireUploadAllowed(PatientOrderEntity order) {
        if (order.getOrderType() != OrderType.LINKS) {
            throw new InvalidWorkflowTransitionException("Only a download-links order has ZIP files.");
        }

        if (order.getStatus() != OrderStatus.IN_PROGRESS) {
            throw new InvalidWorkflowTransitionException(order.getStatus() == OrderStatus.REQUESTED
                    ? "Assign the order to yourself before uploading files."
                    : "Files can only be added while the order is in progress.");
        }

        requireHolder(order, "add files to");
    }

    // ------------------------------------------------------------------ helpers

    private static void requireCd(PatientOrderEntity order) {
        if (order.getOrderType() != OrderType.CD) {
            throw new InvalidWorkflowTransitionException("Only a CD order has a shipment.");
        }
    }

    /** Validates the shipment and puts it on the order (not yet saved). */
    private void applyShipment(PatientOrderEntity order, Shipment shipment) {
        String carrier = clean(shipment == null ? null : shipment.carrier(), 100, "The carrier");
        String tracking = clean(shipment == null ? null : shipment.trackingNumber(), 100, "The tracking number");

        if (carrier == null || tracking == null) {
            throw new InvalidWorkflowTransitionException("Enter the carrier and the tracking number.");
        }

        order.setCarrier(carrier);
        order.setTrackingNumber(tracking);
        order.setShippedOn(shipment.shippedOn() == null ? LocalDate.now(clock) : shipment.shippedOn());
        order.setShipmentNotes(clean(shipment.notes(), MAX_TEXT, "The shipment notes"));
    }

    private PatientOrderEntity require(Long id, long expectedVersion) {
        // 10162026 locked: a state change and a file upload on the same order are decided one after the other
        PatientOrderEntity order = orders.findByIdForUpdate(id).orElseThrow(() -> new InvalidWorkflowTransitionException("Order not found."));

        if (order.getVersion() != expectedVersion) {
            throw new InvalidWorkflowTransitionException("This order was changed by someone else. Reload it and try again.");
        }

        // a patient who is pending deletion is read-only, and so is everything that belongs to the patient
        caseRecordService.requireActiveCase(order.getCaseRecordId());

        return order;
    }

    private void requireHolder(PatientOrderEntity order, String verb) {
        if (!currentUser.isAdmin() && !currentUser.getActorId().equals(order.getClaimedByUserId())) {
            throw new InvalidWorkflowTransitionException("Only the person holding the order or an administrator can " + verb + " it.");
        }
    }

    private void record(PatientOrderEntity order, String type, OrderStatus from, OrderStatus to, String note) {
        PatientOrderEventEntity event = new PatientOrderEventEntity();

        event.setOrderId(order.getId());
        event.setEventType(type);
        event.setFromStatus(from == null ? null : from.name());
        event.setToStatus(to == null ? null : to.name());
        event.setActor(currentUser.getUsername());
        event.setActorUserId(currentUser.getActorId());
        event.setNote(note);
        event.setCreatedAt(clock.instant());
        history.save(event);
    }

    /** Audit lines name the order and the step, never its details. */
    private void audited(PatientOrderEntity order, String type, String message, boolean timeline) {
        audit.logEvent(order.getCaseRecordId(), type, message, null, null, currentUser.getUsername(), timeline);
    }

    private void changed(PatientOrderEntity order, Kind kind) {
        publisher.publishEvent(new OrderChanged(order.getId(), order.getCaseRecordId(), kind, currentUser.getActorId(), order.getVersion()));
    }

    private static String requireReason(String reason, String message) {
        String text = reason == null ? "" : reason.trim();

        if (text.length() < MIN_REASON) {
            throw new InvalidWorkflowTransitionException(message);
        }

        if (text.length() > MAX_REASON) {
            throw new InvalidWorkflowTransitionException("The reason can be at most " + MAX_REASON + " characters.");
        }

        return text;
    }

    /** Trimmed text, null when blank; refuses text that is too long rather than cutting it silently. */
    private static String clean(String text, int max, String what) {
        String value = text == null ? null : text.trim();

        if (value == null || value.isEmpty()) {
            return null;
        }

        if (value.length() > max) {
            throw new InvalidWorkflowTransitionException(what + " can be at most " + max + " characters.");
        }

        return value;
    }
}
