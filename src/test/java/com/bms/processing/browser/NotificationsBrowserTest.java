package com.bms.processing.browser;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage D in a real browser: the bell, Notifications, preferences and the routing administration (now in Alerts > Delivery). */
class NotificationsBrowserTest extends AbstractBrowserTest {

    @Autowired NotificationPublisher publisher;

    @BeforeEach
    void clean() {
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from notification_escalation");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from notification_preference");
        jdbc.update("delete from notification_route");
        jdbc.update("delete from notification_escalation_rule");
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    /** The grid only: the bell's popover repeats notification titles in the page, hidden. */
    private static Locator grid(Page page) {
        return page.locator("#notification-grid");
    }

    private static String sub(String username) {
        return E2eSecurityConfiguration.subjectOf(username);
    }

    private Long seed(String title, String severity, String category, String... recipients) {
        Long id = jdbc.queryForObject("insert into notification (category, severity, title, body, dedupe_key, created_at) "
                + "values (?, ?, ?, 'Open the item to see it.', ?, now()) returning id", Long.class, category, severity, title, "seed:" + title);

        for (String r : recipients) {
            jdbc.update("insert into user_notification (notification_id, recipient_user_id, delivered_at) values (?, ?, now())", id, sub(r));
        }

        return id;
    }

    // ------------------------------------------------------------ bell and center

    @Test
    void theBellCountsOnlyMyUnreadNotificationsAndTheCenterListsOnlyMine() {
        seed("Mine one", "INFO", "TASK_ASSIGNED", "e2e-user");
        seed("Mine two", "WARNING", "INCOMING_STUDY_REVIEW", "e2e-user");
        seed("For someone else", "WARNING", "INCOMING_STUDY_REVIEW", "e2e-user2");

        Page page = loginAs("e2e-user");
        page.getByText("Summary").first().waitFor();

        assertEquals("2", page.locator("#notification-count").innerText().trim());

        page.navigate(url("/notifications"));
        grid(page).getByText("Mine one").first().waitFor();
        assertTrue(grid(page).getByText("Mine two").count() > 0);
        assertEquals(0, grid(page).getByText("For someone else").count(), "another person's notification is not shown");
    }

    @Test
    void acknowledgingAWarningRecordsItAndLowersTheCount() {
        Long id = seed("Needs a decision", "WARNING", "INCOMING_STUDY_REVIEW", "e2e-user");

        Page page = loginAs("e2e-user");
        page.navigate(url("/notifications"));
        grid(page).getByText("Needs a decision").first().waitFor();
        assertTrue(grid(page).getByText("Needs acknowledgment").count() > 0);

        button(page.locator("#notification-grid"), "Acknowledge").first().click();

        page.getByText("0 unread").first().waitFor();
        assertNotNull(jdbc.queryForObject("select acknowledged_at from user_notification where notification_id = ?", java.sql.Timestamp.class, id));
        assertNotNull(jdbc.queryForObject("select read_at from user_notification where notification_id = ?", java.sql.Timestamp.class, id));
    }

    @Test
    void aNotificationPublishedWhileThePageIsOpenAppearsInTheBellWithoutReloading() {
        Page page = loginAs("e2e-user");
        page.getByText("Summary").first().waitFor();
        assertEquals(0, page.locator("#notification-count:visible").count());

        publisher.publish(NotificationRequest.of(NotificationCategory.TASK_ASSIGNED, NotificationSeverity.INFO, "live-1")
                .withText("A task was assigned to you", "Open Tasks to see it.")
                .withRecipients(Set.of(sub("e2e-user"))));

        page.locator("#notification-count").waitFor(new Locator.WaitForOptions().setTimeout(20_000));
        assertEquals("1", page.locator("#notification-count").innerText().trim());

        page.locator("#notification-bell-button").click();
        page.getByText("A task was assigned to you").first().waitFor();
    }

    @Test
    void preferencesAreSavedPerPersonAndNeverAffectOthers() {
        Page page = loginAs("e2e-user");
        page.navigate(url("/notifications"));
        button(page.locator("body"), "Preferences…").click();

        Locator row = overlay(page).locator("[data-category='TASK_OVERDUE']");
        row.getByLabel("Email").check();
        page.waitForTimeout(500);

        assertEquals(1, jdbc.queryForObject("select count(*) from notification_preference where user_id = ? and category = 'TASK_OVERDUE' and email = true and in_app = true",
                Integer.class, sub("e2e-user")));
        assertEquals(0, jdbc.queryForObject("select count(*) from notification_preference where user_id = ?", Integer.class, sub("e2e-user2")));
    }

    @Test
    void aTaskCanBeCreatedFromANotification() {
        Long id = seed("Check the vendor result", "WARNING", "THIRD_PARTY_FAILURE", "e2e-user");

        Page page = loginAs("e2e-user");
        page.navigate(url("/notifications"));
        grid(page).getByText("Check the vendor result").first().waitFor();

        button(page.locator("#notification-grid"), "Create task").first().click();
        Locator dialog = overlay(page);
        assertEquals("Check the vendor result", dialog.getByLabel("Title").inputValue());
        button(dialog, "Create task").click();
        page.getByText("Task created.").first().waitFor();

        assertEquals("NOTIFICATION", jdbc.queryForObject("select source_type from case_task where title = 'Check the vendor result'", String.class));
        assertEquals("notification:" + id, jdbc.queryForObject("select source_ref from case_task where title = 'Check the vendor result'", String.class));
    }

    @Test
    void aViewerReadsNotificationsButCannotCreateTasksFromThem() {
        seed("For the viewer", "INFO", "SYSTEM_HEALTH", "e2e-viewer");

        Page page = loginAs("e2e-viewer");
        page.navigate(url("/notifications"));
        grid(page).getByText("For the viewer").first().waitFor();

        assertEquals(0, button(page.locator("#notification-grid"), "Create task").count());
    }

    // ------------------------------------------------------------ administration

    /** Alerts > Delivery with the built-in routing section open (10202026: the Notification Routing page was folded into Alerts). */
    private void openRouting(Page page) {
        page.navigate(url("/manage/alerts"));
        page.locator("#nc-tab-delivery").click();
        page.locator("#nc-routing-details > [slot=summary]").click();
        page.locator("#nc-builtin-routing").waitFor();
    }

    @Test
    void aSystemAdministratorCanAddARouteAndAnEscalationRuleFromAlertsDelivery() {
        Page page = loginAs("e2e-sysadmin");
        openRouting(page);

        page.locator("#route-add").click();
        Locator dialog = overlay(page);
        dialog.getByLabel("Category").click();
        page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("Case SLA exceeded")).click();
        dialog.getByLabel("Role or group name").fill("user");
        page.locator("#route-save").click();
        page.getByText("Route saved.").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from notification_route where category = 'SLA_EXCEEDED' and target_type = 'ROLE' and target_value = 'USER'", Integer.class));

        page.locator("#rule-add").click();
        page.getByText("Add escalation rule").first().waitFor();
        Locator rule = overlay(page);
        rule.getByLabel("Name", new Locator.GetByLabelOptions().setExact(true)).fill("Escalate study reviews");
        rule.getByLabel("Category").click();
        page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("Incoming study needs review")).click();
        page.locator("#rule-save").click();
        page.getByText("Rule saved.").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from notification_escalation_rule where name = 'Escalate study reviews' and after_minutes = 60 and target_value = 'SYSTEM_ADMIN'", Integer.class));
        // the escalation default is the new High level
        assertEquals("HIGH", jdbc.queryForObject("select min_severity from notification_escalation_rule where name = 'Escalate study reviews'", String.class));
    }

    @Test
    void aRouteCanBeRemovedFromAlertsDeliveryAndTheRetiredPageForwardsThere() {
        jdbc.update("insert into notification_route (category, target_type, target_value, min_severity, enabled) values ('SLA_EXCEEDED', 'ROLE', 'ADMIN', 'WARNING', true)");

        Page page = loginAs("e2e-sysadmin");
        page.navigate(url("/manage/notification-routing"));
        page.waitForURL(java.util.regex.Pattern.compile(".*/manage/alerts$"));
        page.locator("#nc-tab-delivery").click();
        page.locator("#nc-routing-details > [slot=summary]").click();

        // a route written under the old scale reads as High
        page.locator("#routes-grid").getByText("High and above").first().waitFor();
        page.locator("#routes-grid .route-remove").first().click();
        page.waitForCondition(() -> jdbc.queryForObject("select count(*) from notification_route where category = 'SLA_EXCEEDED'", Integer.class) == 0);
    }

    @Test
    void aSystemAdministratorCanRetryAFailedEmailFromAlertsDelivery() {
        jdbc.update("insert into email_outbox (to_addresses, subject, body, status, attempts, next_attempt_at, last_error_type, created_at) "
                + "values ('someone@example.test', 'Prism: Test', 'body', 'FAILED', 8, now(), 'java.net.ConnectException', now())");

        Page page = loginAs("e2e-sysadmin");
        page.navigate(url("/manage/alerts"));
        page.locator("#nc-tab-delivery").click();
        page.getByText("Prism: Test").first().waitFor();
        page.locator("[aria-label='Retry this email']").first().click();

        page.waitForCondition(() -> "PENDING".equals(jdbc.queryForObject("select status from email_outbox", String.class)));
        assertEquals(0, jdbc.queryForObject("select attempts from email_outbox", Integer.class));
    }

    @Test
    void routingIsPartOfAlertsSoItOpensForTheSamePeopleAndEscalationStaysWithSystemAdministrators() {
        for (String who : new String[] {"e2e-user", "e2e-viewer"}) {
            Page page = loginAs(who);
            page.navigate(url("/manage/alerts"));
            assertFalse(appears(page, "#nc-tab-delivery"), who + " must not reach the workspace");
            page.navigate(url("/manage/notification-routing"));
            assertFalse(appears(page, "#route-add"), who + " must not reach routing through the old address");
        }

        // an administrator in the Prism organization manages routes, but escalation rules are for system administrators
        Page admin = loginAs("e2e-admin");
        openRouting(admin);
        assertTrue(appears(admin, "#route-add"));
        assertFalse(appears(admin, "#rule-add"), "escalation rules are for system administrators");
        assertTrue(admin.locator("#nc-escalation-panel").innerText().contains("managed by system administrators"));

        Page sys = loginAs("e2e-sysadmin");
        openRouting(sys);
        assertTrue(appears(sys, "#route-add"));
        assertTrue(appears(sys, "#rule-add"));
    }

    /** True when the element shows up within a few seconds. Checking a count right after load would pass before the page has rendered. */
    private static boolean appears(Page page, String selector) {
        try {
            page.locator(selector).waitFor(new Locator.WaitForOptions().setTimeout(5_000));

            return true;
        } catch (com.microsoft.playwright.PlaywrightException ex) {
            return false;
        }
    }
}
