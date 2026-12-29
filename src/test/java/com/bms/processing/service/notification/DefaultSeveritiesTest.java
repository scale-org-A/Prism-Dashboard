package com.bms.processing.service.notification;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.service.order.OrderEvents;
import com.bms.processing.service.order.OrderNotificationTriggers;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10202026 The severity scale: what each kind of event is announced with by default. The whole table is written out here so that moving
 * any event to another level is a visible, deliberate change.
 */
class DefaultSeveritiesTest {

    private static final Map<NotificationCategory, NotificationSeverity> EXPECTED = new EnumMap<>(NotificationCategory.class);

    private static void expect(NotificationSeverity severity, NotificationCategory... categories) {
        for (NotificationCategory category : categories) {
            EXPECTED.put(category, severity);
        }
    }

    static {
        // NORMAL: routine events somebody should act on
        expect(NotificationSeverity.NORMAL, NotificationCategory.INCOMING_STUDY_REVIEW, NotificationCategory.ORDER_CREATED,
                NotificationCategory.ORDER_READY_FOR_BMS, NotificationCategory.ORDER_DEADLINE_NEAR, NotificationCategory.TASK_DUE_SOON,
                NotificationCategory.TURNAROUND_APPROACHING, NotificationCategory.CASE_PROCESSED, NotificationCategory.STUDY_RECEIVED);

        // HIGH: time-sensitive exceptions
        expect(NotificationSeverity.HIGH, NotificationCategory.DEMOGRAPHIC_MISMATCH, NotificationCategory.INCOMPLETE_TRANSFER,
                NotificationCategory.TASK_OVERDUE, NotificationCategory.SLA_EXCEEDED, NotificationCategory.THIRD_PARTY_FAILURE,
                NotificationCategory.PROTOCOL_VALIDATION_FAILED, NotificationCategory.SECURE_SHARE_DELIVERY_FAILED,
                NotificationCategory.WORKFLOW_BLOCKER, NotificationCategory.SYSTEM_HEALTH, NotificationCategory.EMAIL_DELIVERY_FAILED,
                NotificationCategory.ORDER_OVERDUE, NotificationCategory.ORDER_BLOCKED, NotificationCategory.ORDER_ESCALATED,
                NotificationCategory.TURNAROUND_EXCEEDED);

        // INFO: something to know
        expect(NotificationSeverity.INFO, NotificationCategory.CASE_ASSIGNED, NotificationCategory.TASK_ASSIGNED,
                NotificationCategory.SECURE_SHARE_EXPIRING, NotificationCategory.ORDER_CLAIMED, NotificationCategory.ORDER_COMPLETED,
                NotificationCategory.ORDER_CANCELLED, NotificationCategory.WORKFLOW_UNBLOCKED, NotificationCategory.PATIENT_CREATED,
                NotificationCategory.IMAGES_RECEIVED, NotificationCategory.PROCESSING_STARTED, NotificationCategory.CASE_COMPLETED);
    }

    @Test
    void everyCategoryHasItsSeverityAndTheTableCoversThemAll() {
        for (NotificationCategory category : NotificationCategory.values()) {
            assertEquals(EXPECTED.get(category), DefaultSeverities.of(category), category.name());
        }
    }

    @Test
    void nothingIsCriticalByDefault() {
        for (NotificationCategory category : NotificationCategory.values()) {
            assertNotEquals(NotificationSeverity.CRITICAL, DefaultSeverities.of(category), category + ": critical is for a confirmed major incident");
        }
    }

    @Test
    void aNewCdOrLinksOrderIsNormalNeverCritical() {
        for (OrderEvents.Kind kind : OrderEvents.Kind.values()) {
            var request = OrderNotificationTriggers.requestFor(new OrderEvents.OrderChanged(5L, 6L, kind, "tester-sub", 1L));

            if (request != null) {
                assertNotEquals(NotificationSeverity.CRITICAL, request.severity(), "an order event is never critical: " + kind);
            }
        }

        var created = OrderNotificationTriggers.requestFor(new OrderEvents.OrderChanged(5L, 6L, OrderEvents.Kind.CREATED, "tester-sub", 1L));

        assertEquals(NotificationSeverity.NORMAL, created.severity());
        assertEquals(NotificationCategory.ORDER_CREATED, created.category());
    }

    @Test
    void healthIsCriticalOnlyWhenACriticalComponentIsDown() {
        assertEquals(NotificationSeverity.CRITICAL, DefaultSeverities.forHealth(false, true, true));
        assertEquals(NotificationSeverity.HIGH, DefaultSeverities.forHealth(false, true, false), "a less important component being down is high");
        assertEquals(NotificationSeverity.HIGH, DefaultSeverities.forHealth(false, false, true), "degraded is high, not critical");
        assertEquals(NotificationSeverity.INFO, DefaultSeverities.forHealth(true, false, true), "a recovery is information");
    }

    @Test
    void theScaleIsOrderedFromInfoToCritical() {
        assertTrue(NotificationSeverity.CRITICAL.atLeast(NotificationSeverity.HIGH));
        assertTrue(NotificationSeverity.HIGH.atLeast(NotificationSeverity.NORMAL));
        assertTrue(NotificationSeverity.NORMAL.atLeast(NotificationSeverity.INFO));
        assertFalse(NotificationSeverity.NORMAL.atLeast(NotificationSeverity.HIGH));
    }

    @Test
    void anOldStoredWarningReadsAsHighAndNothingElseIsRewritten() {
        assertEquals(NotificationSeverity.HIGH, NotificationSeverity.fromStored("WARNING"));
        assertEquals(NotificationSeverity.HIGH, NotificationSeverity.fromStored(" warning "));
        assertEquals(NotificationSeverity.CRITICAL, NotificationSeverity.fromStored("CRITICAL"), "history that was critical stays critical");
        assertEquals(NotificationSeverity.INFO, NotificationSeverity.fromStored("INFO"));
        assertEquals(NotificationSeverity.NORMAL, NotificationSeverity.fromStored("NORMAL"));
        assertEquals(NotificationSeverity.NORMAL, NotificationSeverity.fromStored("SOMETHING_ELSE"), "unknown text is not an error and not an alarm");
    }
}
