package com.bms.processing.views;

import com.bms.processing.views.analytics.AnalyticsView;
import com.bms.processing.views.work.TasksView;
import com.bms.processing.views.work.TasksView.Scope;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Old addresses keep working: each is a real route that forwards to a page that exists. */
class LegacyRedirectsTest {

    private static Set<String> routesOf(Class<?>... views) {
        Set<String> routes = new HashSet<>();

        for (Class<?> view : views) {
            routes.add(view.getAnnotation(Route.class).value());
        }

        return routes;
    }

    @Test
    void everyRetiredAddressIsARoutedClassThatRequiresSignIn() {
        Set<String> routed = new HashSet<>();

        for (Class<?> redirect : LegacyRedirects.class.getDeclaredClasses()) {
            Route route = redirect.getAnnotation(Route.class);

            if (route != null) {
                routed.add(route.value());
                assertNotNull(redirect.getAnnotation(PermitAll.class), redirect.getSimpleName() + " must not be open to anonymous callers");
            }
        }

        assertEquals(LegacyRedirects.TARGETS.keySet(), routed);
    }

    @Test
    void everyTargetIsAPageThatExists() {
        Set<String> real = routesOf(SummaryView.class, TasksView.class, AnalyticsView.class, UpcomingView.class,
                com.bms.processing.views.manage.NotificationCenterAdminView.class);

        for (String target : LegacyRedirects.TARGETS.values()) {
            String path = target.contains("?") ? target.substring(0, target.indexOf('?')) : target;
            assertTrue(real.contains(path), "'" + target + "' does not lead to a page");
        }
    }

    @Test
    void theTaskAddressesCarryTheScopeTheyUsedToMean() {
        assertEquals("tasks?scope=mine", LegacyRedirects.TARGETS.get("tasks/mine"));
        assertEquals("tasks?scope=team", LegacyRedirects.TARGETS.get("tasks/team"));
        assertEquals("tasks?scope=overdue", LegacyRedirects.TARGETS.get("tasks/overdue"));

        for (String address : Arrays.asList("tasks/mine", "tasks/team", "tasks/overdue")) {
            String scope = LegacyRedirects.TARGETS.get(address).substring(LegacyRedirects.TARGETS.get(address).indexOf('=') + 1);
            assertEquals(Scope.parse(scope).name().toLowerCase(), scope, "the scope in " + address + " is one the Tasks page understands");
        }
    }

    @Test
    void theOldNotificationCenterAddressForwardsToAlerts() {
        assertEquals("manage/alerts", LegacyRedirects.TARGETS.get("manage/notifications"));
        assertEquals("manage/alerts", com.bms.processing.views.manage.NotificationCenterAdminView.class.getAnnotation(Route.class).value());

        // the personal inbox keeps its own address and is not mistaken for the old one
        assertEquals("notifications", NotificationCenterView.class.getAnnotation(Route.class).value());
        assertFalse(LegacyRedirects.TARGETS.containsKey("notifications"));
    }

    @Test
    void theEarlierEmailSetupAndNotificationRoutingAddressesForwardToAlerts() {
        // 10202026 both pages were folded into Alerts > Delivery: the old addresses keep working, nothing is shown at them
        assertEquals("manage/alerts", LegacyRedirects.TARGETS.get("manage/notifications/legacy"));
        assertEquals("manage/alerts", LegacyRedirects.TARGETS.get("manage/notification-routing"));
        assertEquals("manage/notifications/legacy", LegacyRedirects.EarlierEmailSetup.class.getAnnotation(Route.class).value());
        assertEquals("manage/notification-routing", LegacyRedirects.NotificationRouting.class.getAnnotation(Route.class).value());
    }

    @Test
    void anUnknownOrMissingScopeShowsMyTasks() {
        assertEquals(Scope.MINE, Scope.parse(null));
        assertEquals(Scope.MINE, Scope.parse(""));
        assertEquals(Scope.MINE, Scope.parse("everything"));
        assertEquals(Scope.OVERDUE, Scope.parse(" Overdue "));
        assertEquals(Scope.COMPLETED, Scope.parse("completed"));
    }
}
