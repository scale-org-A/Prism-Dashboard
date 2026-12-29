package com.bms.processing.browser;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10192026 Two different things carry two different names. <b>Notifications</b> is each person's inbox. <b>Alerts</b> is the
 * administration workspace (Automation Rules, Recipients &amp; Groups, Email Templates, Delivery). The menu, the page headings and the
 * addresses keep them apart, each is open to the people it is meant for, and the old address of the workspace still works.
 */
class AlertsAndInboxBrowserTest extends AbstractBrowserTest {

    @org.junit.jupiter.api.AfterEach
    void removeSeededNotifications() {
        jdbc.update("delete from user_notification where notification_id in (select id from notification where dedupe_key like 'navseed:%')");
        jdbc.update("delete from notification where dedupe_key like 'navseed:%'");
    }

    @SuppressWarnings("unchecked")
    private static List<String> menu(Page page) {
        page.waitForSelector("vaadin-side-nav-item", new Page.WaitForSelectorOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.ATTACHED));

        return (List<String>) page.evaluate("[...document.querySelectorAll('vaadin-side-nav-item')].map(i => i.textContent.trim())");
    }

    private static boolean appears(Page page, String selector) {
        page.waitForLoadState();
        page.waitForTimeout(600);

        return page.locator(selector).count() > 0;
    }

    @Test
    void theMenuOffersTheInboxToEveryoneWhoReadsAndAlertsOnlyToThoseWhoManageThem() {
        for (String who : List.of("e2e-user", "e2e-viewer", "e2e-bms", "e2e-prism")) {
            List<String> items = menu(loginAs(who));

            assertTrue(items.contains("Notifications"), who + " has the Notifications entry");
            assertFalse(items.contains("Alerts"), who + " does not configure alerts");
            assertFalse(items.contains("My Notifications"), "the menu entry is exactly Notifications for " + who);
        }

        // an administrator outside PRISM manages users, not alerts: the same rule as before the rename
        List<String> bmsAdmin = menu(loginAs("e2e-boss-bms"));
        assertTrue(bmsAdmin.contains("Notifications"));
        assertFalse(bmsAdmin.contains("Alerts"));

        for (String who : List.of("e2e-admin", "e2e-sysadmin", "e2e-sysonly")) {
            List<String> items = menu(loginAs(who));

            assertTrue(items.contains("Notifications"), who + " has the Notifications entry");
            assertTrue(items.contains("Alerts"), who + " manages alerts");
            assertFalse(items.contains("Notification Center"), "the old name is gone for " + who);
        }
    }

    @Test
    void theWorkspaceIsCalledAlertsWithItsFourSectionsAndTheInboxIsCalledNotifications() {
        Page page = loginAs("e2e-admin");

        page.navigate(url("/manage/alerts"));
        page.locator("#nc-tab-rules").waitFor();
        assertEquals("Alerts", page.locator("h2.prism-page-title").innerText());
        assertTrue(page.title().contains("Alerts"), "browser tab: " + page.title());
        assertEquals(List.of("Automation Rules", "Recipients & Groups", "Email Templates", "Delivery"),
                page.locator("vaadin-tabs vaadin-tab").allInnerTexts().stream().map(String::trim).toList());
        assertEquals("Alerts sections", page.locator("vaadin-tabs").first().getAttribute("aria-label"));

        page.navigate(url("/notifications"));
        page.locator("h2.prism-page-title").waitFor();
        assertEquals("Notifications", page.locator("h2.prism-page-title").innerText());
        assertTrue(page.title().contains("Notifications"), "browser tab: " + page.title());
    }

    @Test
    void theTwoPagesDoNotShareTheirTools() {
        Page page = loginAs("e2e-admin");

        page.navigate(url("/notifications"));
        page.locator("h2.prism-page-title").waitFor();
        assertFalse(appears(page, "#nc-tab-rules"), "the inbox has no rule tools");
        assertFalse(appears(page, "#nc-create-rule"));

        page.navigate(url("/manage/alerts"));
        page.locator("#nc-tab-rules").waitFor();
        assertEquals(0, page.locator("h2.prism-page-title", new Page.LocatorOptions().setHasText("Notifications")).count(),
                "the workspace is not the inbox");
    }

    @Test
    void theOldAddressStillWorksAndLeadsToAlerts() {
        Page page = loginAs("e2e-admin");

        page.navigate(url("/manage/notifications"));
        page.waitForURL(Pattern.compile(".*/manage/alerts$"));
        page.locator("#nc-tab-rules").waitFor();
        assertEquals("Alerts", page.locator("h2.prism-page-title").innerText());

        // 10202026 the bookmarks to the earlier email setup and to Notification Routing lead to Alerts too: their pages are retired
        for (String old : List.of("/manage/notifications/legacy", "/manage/notification-routing")) {
            page.navigate(url(old));
            page.waitForURL(Pattern.compile(".*/manage/alerts$"));
            page.locator("#nc-tab-rules").waitFor();
            assertEquals("Alerts", page.locator("h2.prism-page-title").innerText(), old);
        }
    }

    /** Clicks a menu entry the way a person does: open its section if it is folded, then click the entry by its exact visible text. */
    private static void clickMenu(Page page, String section, String label) {
        Locator group = page.locator("vaadin-side-nav[data-group='" + section + "']");
        group.waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.ATTACHED));

        if (Boolean.TRUE.equals(group.evaluate("e => e.collapsed"))) {
            group.locator("[slot=label]").click();
            page.waitForCondition(() -> !Boolean.TRUE.equals(group.evaluate("e => e.collapsed")));
        }

        group.locator("vaadin-side-nav-item").filter(new Locator.FilterOptions().setHasText(label)).click();
    }

    @Test
    void clickingNotificationsUnderManagementOpensTheInboxAndClickingAlertsUnderAdministrationOpensTheWorkspace() {
        Page page = loginAs("e2e-admin");

        clickMenu(page, "Management", "Notifications");
        page.waitForURL(Pattern.compile(".*/notifications$"));
        page.locator("h2.prism-page-title", new Page.LocatorOptions().setHasText("Notifications")).waitFor();
        assertFalse(appears(page, "#nc-tab-rules"), "the inbox is not the workspace");

        clickMenu(page, "Administration", "Alerts");
        page.waitForURL(Pattern.compile(".*/manage/alerts$"));
        page.locator("#nc-tab-rules").waitFor();
        assertEquals("Alerts", page.locator("h2.prism-page-title").innerText());

        // and back again: the entry keeps working after leaving it
        clickMenu(page, "Management", "Notifications");
        page.waitForURL(Pattern.compile(".*/notifications$"));
        page.locator("h2.prism-page-title", new Page.LocatorOptions().setHasText("Notifications")).waitFor();
    }

    /** One notification of every category and severity, some resolved and some hidden, so the inbox is as full as a real one. */
    private void seedEveryKindOfNotification(String... recipients) {
        int n = 0;

        for (var category : com.bms.processing.model.NotificationCategory.values()) {
            String severity = new String[] {"INFO", "WARNING", "CRITICAL", "NORMAL", "HIGH"}[n % 5];
            boolean resolved = n % 4 == 0;
            Long id = jdbc.queryForObject("insert into notification (category, severity, title, body, dedupe_key, created_at, state, resolved_at, resolved_reason) "
                    + "values (?, ?, ?, 'Open the item to see it.', ?, now(), ?, ?, ?) returning id", Long.class,
                    category.name(), severity, "Seed " + category.name(), "navseed:" + category.name(), resolved ? "RESOLVED" : "ACTIVE",
                    resolved ? java.sql.Timestamp.from(java.time.Instant.now()) : null, resolved ? "CONDITION_ENDED" : null);

            for (String r : recipients) {
                jdbc.update("insert into user_notification (notification_id, recipient_user_id, delivered_at, dismissed_at) values (?, ?, now(), ?)",
                        id, E2eSecurityConfiguration.subjectOf(r), n % 5 == 0 ? java.sql.Timestamp.from(java.time.Instant.now()) : null);
            }

            n++;
        }
    }

    @Test
    void theNotificationsEntryWorksFromEveryPageForEveryoneWhoHasIt() {
        seedEveryKindOfNotification("e2e-user", "e2e-viewer", "e2e-bms", "e2e-boss-bms", "e2e-sysonly");

        for (String who : List.of("e2e-user", "e2e-viewer", "e2e-bms", "e2e-boss-bms", "e2e-sysonly")) {
            Page page = loginAs(who);

            // a system administrator alone reads no patient work, so the Tasks page is not theirs
            for (String from : "e2e-sysonly".equals(who) ? List.of("/", "/notifications") : List.of("/", "/tasks", "/notifications")) {
                page.navigate(url(from));
                page.locator("vaadin-side-nav-item").first().waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.ATTACHED));

                clickMenu(page, "Management", "Notifications");
                page.waitForURL(Pattern.compile(".*/notifications$"));
                page.locator("h2.prism-page-title", new Page.LocatorOptions().setHasText("Notifications")).waitFor();
            }
        }
    }

    @Test
    void theBellLeadsToTheSameInbox() {
        Page page = loginAs("e2e-user");

        page.locator("#notification-bell-button").click();
        page.locator("#notification-open-center").click();
        page.waitForURL(Pattern.compile(".*/notifications$"));
    }

    @Test
    void theOldAddressDoesNotOpenTheWorkspaceToPeopleWhoCouldNotOpenItBefore() {
        for (String who : List.of("e2e-user", "e2e-viewer", "e2e-bms", "e2e-boss-bms")) {
            Page page = loginAs(who);

            page.navigate(url("/manage/notifications"));
            assertFalse(appears(page, "#nc-tab-rules"), who + " must not reach the workspace through the old address");

            page.navigate(url("/manage/alerts"));
            assertFalse(appears(page, "#nc-tab-rules"), who + " must not reach the workspace");
        }
    }

    @Test
    void everyoneWhoReadsCanOpenTheirOwnInbox() {
        for (String who : List.of("e2e-user", "e2e-viewer", "e2e-bms", "e2e-prism", "e2e-admin", "e2e-sysonly")) {
            Page page = loginAs(who);

            page.navigate(url("/notifications"));
            page.locator("h2.prism-page-title").waitFor();

            assertEquals("Notifications", page.locator("h2.prism-page-title").innerText(), who);
        }
    }
}
