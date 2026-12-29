package com.bms.processing.browser;

import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The Summary after the Operational Queues section was removed: the five count cards and the original widgets are still there,
 * can still be customized per person (the choice follows the person's Keycloak subject, not the browser), and a layout saved
 * while the queues widget existed still loads.
 */
class SummaryPreferencesBrowserTest extends AbstractBrowserTest {

    @BeforeEach
    void clean() {
        jdbc.update("delete from user_dashboard_preference");
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    // ------------------------------------------------------------ the queues are gone

    @Test
    void theSummaryHasTheFiveCountCardsTheThreeTopWidgetsAndTheLowerSectionsAndNoQueues() {
        seedCase("PRF0", PatientStatus.PROCESSING);

        Page page = loginAs("e2e-admin");
        page.locator(".dashboard-metric-card").first().waitFor();

        assertEquals(5, page.locator(".dashboard-metric-card").count(), "Upcoming, Processing, Processed, Errors and Completed");
        for (String widget : List.of("Needs Attention", "Processing", "Recent Activity", "Upcoming", "Errors", "Processed", "Completed (Last 30 Days)")) {
            assertTrue(page.locator("h3:text-is(\"" + widget + "\")").count() > 0, widget + " is still on the Summary");
        }

        assertEquals(0, page.getByText("Operational Queues").count());
        assertEquals(0, page.locator("#queue-grid").count());
        assertEquals(0, page.locator("[data-queue]").count());
    }

    @Test
    void customizeOffersTheRemainingWidgetsAndNoQueuesControl() {
        Page page = loginAs("e2e-admin");
        page.locator(".dashboard-metric-card").first().waitFor();

        page.getByText("Customize").first().click();
        Locator dialog = overlay(page);
        dialog.getByLabel("Needs Attention").waitFor();

        for (String label : List.of("Needs Attention", "Recent Activity", "Upcoming", "Errors", "Processed", "Completed (Last 30 Days)")) {
            assertEquals(1, dialog.getByLabel(label).count(), label + " can still be shown or hidden");
        }

        assertEquals(0, dialog.getByLabel("Operational Queues").count(), "no control for the removed section");
        assertFalse(dialog.innerText().contains("Queues"));
    }

    // ------------------------------------------------------------ customization still works and follows the person

    @Test
    void aWidgetCanBeHiddenAndRestoredAndTheChoiceFollowsThePersonToAnotherBrowser() {
        seedCase("PRF1", PatientStatus.PROCESSING);

        Page first = loginAs("e2e-admin");
        first.locator("h3:text-is(\"Recent Activity\")").first().waitFor();

        first.getByText("Customize").first().click();
        overlay(first).getByLabel("Recent Activity").uncheck();
        button(overlay(first), "Save").click();
        first.waitForTimeout(1000);

        first.reload();
        first.getByText("Needs Attention").first().waitFor();
        assertEquals(0, first.locator("h3:text-is(\"Recent Activity\")").count(), "hidden after a reload");

        Page second = loginAs("e2e-admin");
        second.getByText("Needs Attention").first().waitFor();
        assertEquals(0, second.locator("h3:text-is(\"Recent Activity\")").count(),
                "a second browser of the same person sees the same layout");

        Page other = loginAs("e2e-user");
        other.locator("h3:text-is(\"Recent Activity\")").first().waitFor();

        second.getByText("Customize").first().click();
        button(overlay(second), "Reset to defaults").click();
        second.reload();
        second.locator("h3:text-is(\"Recent Activity\")").first().waitFor();

        assertEquals(0, jdbc.queryForObject("select count(*) from user_dashboard_preference where keycloak_user_id = ?", Integer.class,
                E2eSecurityConfiguration.subjectOf("e2e-admin")), "reset removes the stored row");
    }

    // ------------------------------------------------------------ layouts saved before the removal

    @Test
    void aLayoutSavedWhileTheQueuesWidgetExistedStillLoadsAndKeepsEveryOtherChoice() {
        // a person who hid the queues AND the Processed section, put Completed first and chose two per row
        jdbc.update("insert into user_dashboard_preference (created_at, keycloak_user_id, preferences, schema_version, updated_at) "
                        + "values (now(), ?, ?, 1, now())",
                E2eSecurityConfiguration.subjectOf("e2e-user"),
                "{\"version\":1,\"lowerLayout\":\"TWO_COLUMN\",\"lowerOrder\":[\"COMPLETED\",\"QUEUES\",\"ERRORS\"],\"hidden\":[\"QUEUES\",\"PROCESSED\"]}");

        Page page = loginAs("e2e-user");
        page.locator(".dashboard-metric-card").first().waitFor();

        assertEquals(5, page.locator(".dashboard-metric-card").count(), "the page renders instead of failing on the unknown name");
        assertEquals(0, page.getByText("Operational Queues").count());
        assertEquals(0, page.locator("h3:text-is(\"Processed\")").count(), "the Processed section they hid is still hidden");
        assertTrue(page.locator("h3:text-is(\"Errors\")").count() > 0, "and the ones they did not hide are shown");

        page.getByText("Customize").first().click();
        Locator dialog = overlay(page);
        dialog.getByLabel("Needs Attention").waitFor();

        assertFalse(dialog.getByLabel("Processed").isChecked(), "what they hid stays hidden");
        assertTrue(dialog.getByLabel("Errors").isChecked());
        assertTrue(dialog.getByText("Two per row").count() > 0, "the two-column choice survived");

        // saving an unchanged layout writes nothing (it already loads correctly); the next real change rewrites it without the removed name
        dialog.getByLabel("Recent Activity").uncheck();
        button(dialog, "Save").click();
        page.waitForTimeout(1000);

        String stored = jdbc.queryForObject("select preferences from user_dashboard_preference where keycloak_user_id = ?", String.class,
                E2eSecurityConfiguration.subjectOf("e2e-user"));

        assertFalse(stored.contains("QUEUES"), stored);
        assertTrue(stored.contains("TWO_COLUMN") && stored.contains("PROCESSED"), stored);
    }

    @Test
    void aStoredLayoutThatCannotBeReadAtAllFallsBackToTheDefaults() {
        jdbc.update("insert into user_dashboard_preference (created_at, keycloak_user_id, preferences, schema_version, updated_at) "
                        + "values (now(), ?, 'this is not json', 1, now())",
                E2eSecurityConfiguration.subjectOf("e2e-user2"));

        Page page = loginAs("e2e-user2");
        page.locator(".dashboard-metric-card").first().waitFor();

        assertEquals(5, page.locator(".dashboard-metric-card").count());
        page.locator("h3:text-is(\"Recent Activity\")").first().waitFor();
    }
}
