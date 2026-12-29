package com.bms.processing.service.order;

/**
 * Domain events published by the order service. The notification module listens to them; the order service knows nothing
 * about notifications. They carry ids only, never patient data or the free text of an order.
 */
public final class OrderEvents {

    private OrderEvents() {
    }

    public enum Kind {
        CREATED, CLAIMED, BLOCKED, UNBLOCKED, READY_FOR_BMS, COMPLETED, CANCELLED
    }

    /**
     * Something happened to an order. {@code actorUserId} is the person who did it (they are not told about their own action).
     * {@code stamp} is the order's version after the change, so each real change has its own identity and a retried
     * delivery of the same change has the same one.
     */
    public record OrderChanged(Long orderId, Long caseId, Kind kind, String actorUserId, long stamp) {
    }
}
