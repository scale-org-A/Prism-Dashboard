package com.bms.processing.service.notification;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.service.notification.DefaultRoutes.Target;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who is told by default: the order and turnaround categories, and the fact that no category can be forgotten. */
class DefaultRoutesTest {

    private static List<String> targets(NotificationCategory category) {
        return DefaultRoutes.forCategory(category).stream()
                .map(t -> t.type() + (t.value() == null ? "" : ":" + t.value())).collect(Collectors.toList());
    }

    @Test
    void everyCategoryHasADefaultRouteAnswer() {
        for (NotificationCategory category : NotificationCategory.values()) {
            assertNotNull(DefaultRoutes.forCategory(category), category.name());
            assertTrue(category.name().length() <= 30, category + " must fit the category column");
            assertFalse(category.label().isBlank());
        }
    }

    @Test
    void ordersGoToTheOrganizationThatMustActOnThem() {
        assertEquals(List.of("GROUP:PRISM"), targets(NotificationCategory.ORDER_CREATED));
        assertEquals(List.of("GROUP:PRISM"), targets(NotificationCategory.ORDER_DEADLINE_NEAR));
        assertEquals(List.of("GROUP:PRISM"), targets(NotificationCategory.ORDER_OVERDUE));
        assertEquals(List.of("GROUP:PRISM"), targets(NotificationCategory.ORDER_COMPLETED));
        assertEquals(List.of("GROUP:BMS"), targets(NotificationCategory.ORDER_READY_FOR_BMS));
        assertEquals(List.of("GROUP:BMS"), targets(NotificationCategory.ORDER_CLAIMED));
        assertEquals(List.of("GROUP:PRISM", "GROUP:BMS"), targets(NotificationCategory.ORDER_BLOCKED));
        assertEquals(List.of("GROUP:PRISM", "GROUP:BMS"), targets(NotificationCategory.ORDER_CANCELLED));
    }

    @Test
    void theEscalationHasNoDefaultAudienceSoOnlyTheLeadsChosenByTheJobAreTold() {
        assertEquals(List.of(), DefaultRoutes.forCategory(NotificationCategory.ORDER_ESCALATED));
    }

    @Test
    void turnaroundAndUnblockedNoticesGoToTheCaseOwnerAndAdministrators() {
        List<Target> expected = List.of(new Target(RouteTargetType.CASE_OWNER, null), new Target(RouteTargetType.ROLE, "ADMIN"));

        assertEquals(expected, DefaultRoutes.forCategory(NotificationCategory.TURNAROUND_EXCEEDED));
        assertEquals(expected, DefaultRoutes.forCategory(NotificationCategory.WORKFLOW_UNBLOCKED));
    }

    @Test
    void noOrderNoticeGoesToSystemAdministratorsWhoDoNotReadPatientWork() {
        for (NotificationCategory category : NotificationCategory.values()) {
            if (category.name().startsWith("ORDER_") || category == NotificationCategory.TURNAROUND_EXCEEDED
                    || category == NotificationCategory.WORKFLOW_UNBLOCKED) {
                assertFalse(targets(category).contains("ROLE:SYSTEM_ADMIN"), category.name());
            }
        }
    }
}
