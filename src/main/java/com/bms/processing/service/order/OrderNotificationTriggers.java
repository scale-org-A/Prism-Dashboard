package com.bms.processing.service.order;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.order.OrderEvents.OrderChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * Turns order events into notifications. Handled AFTER_COMMIT, so nobody is told about a change that was rolled back, and
 * isolated, so a problem here is logged by exception type and never affects the order.
 *
 * Texts are generic on purpose: they appear in emails and previews, and an order's details can contain personal data.
 * The dedupe key names the order and the change, so a redelivered event is published once; a block that is lifted and
 * raised again is a new change and is announced again. Who receives what is set by the routes (see DefaultRoutes).
 */
@Component
public class OrderNotificationTriggers {

    private static final Logger log = LoggerFactory.getLogger(OrderNotificationTriggers.class);

    private final NotificationPublisher publisher;
    private final com.bms.processing.repository.PatientOrderRepository orders;

    public OrderNotificationTriggers(NotificationPublisher publisher, com.bms.processing.repository.PatientOrderRepository orders) {
        this.publisher = publisher;
        this.orders = orders;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onOrderChanged(OrderChanged event) {
        try {
            NotificationRequest request = requestFor(event);

            if (request != null) {
                // 10182026: the site, the order type and the due time let automation rules filter and fill their messages
                var order = orders.findById(event.orderId());

                publisher.publish(request
                        .withOrder(event.orderId())
                        .withCase(event.caseId(), order.map(o -> o.getSiteName()).orElse(null), null)
                        .withActor(event.actorUserId())
                        .withAttribute(NotificationRequest.ORDER_TYPE, order.map(o -> o.getOrderType() == null ? null : o.getOrderType().name()).orElse(null))
                        .withAttribute(NotificationRequest.DEADLINE, order.map(o -> o.getDueAt() == null ? null : String.valueOf(o.getDueAt().getEpochSecond())).orElse(null)));
            }
        } catch (RuntimeException ex) {
            log.warn("Notification for an order change failed: {}", ex.getClass().getSimpleName());
        }
    }

    /** The notification for a change, or null when the change is not announced. Public for tests. */
    public static NotificationRequest requestFor(OrderChanged event) {
        String once = "ORDER:" + event.orderId() + ":" + event.kind();
        String perChange = once + ":" + event.stamp();

        return switch (event.kind()) {
            case CREATED -> NotificationRequest.of(NotificationCategory.ORDER_CREATED, once)
                    .withText("Urgent patient order received", "A patient order is due by the end of the next business day. Open the patient's Orders tab or Tasks to claim it.");
            case CLAIMED -> NotificationRequest.of(NotificationCategory.ORDER_CLAIMED, perChange)
                    .withText("A patient order was claimed", "Prism has started on a patient order. Open the patient's Orders tab to follow it.");
            case BLOCKED -> NotificationRequest.of(NotificationCategory.ORDER_BLOCKED, perChange)
                    .withText("A patient order is blocked", "Prism cannot continue with a patient order. Open the patient's Orders tab to see why.");
            case READY_FOR_BMS -> NotificationRequest.of(NotificationCategory.ORDER_READY_FOR_BMS, once)
                    .withText("A patient order is ready for BMS", "Prism has prepared a patient order. Open the patient's Orders tab to complete it.");
            case COMPLETED -> NotificationRequest.of(NotificationCategory.ORDER_COMPLETED, once)
                    .withText("A patient order was completed", "BMS completed a patient order.");
            case CANCELLED -> NotificationRequest.of(NotificationCategory.ORDER_CANCELLED, once)
                    .withText("A patient order was cancelled", "A patient order was cancelled. Open the patient's Orders tab to see it.");
            case UNBLOCKED -> null;
        };
    }
}
