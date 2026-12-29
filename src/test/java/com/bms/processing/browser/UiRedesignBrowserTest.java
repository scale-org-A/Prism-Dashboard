package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage G in a real browser: navigation, theme, accessibility, read-only roles, friendly error pages, the patient workspace. */
class UiRedesignBrowserTest extends AbstractBrowserTest {

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private static String themeAttribute(Page page) {
        return (String) page.evaluate("document.documentElement.getAttribute('theme')");
    }

    private static String cssOf(Page page, String selector, String property) {
        return (String) page.evaluate("(a) => getComputedStyle(document.querySelector(a[0]))[a[1]]", new Object[] {selector, property});
    }

    private static boolean appears(Page page, String selector) {
        try {
            page.locator(selector).waitFor(new Locator.WaitForOptions().setTimeout(5_000));

            return true;
        } catch (com.microsoft.playwright.PlaywrightException ex) {
            return false;
        }
    }

    // ------------------------------------------------------------ navigation

    private static boolean expanded(Page page, String group) {
        // what a person sees: the first entry of a section is shown only while the section is open
        return page.locator("vaadin-side-nav[data-group='" + group + "'] vaadin-side-nav-item").first().isVisible();
    }

    @Test
    void theMenuHasThreeSectionsAndOnlyOperationsStartsOpen() {
        Page page = loginAs("e2e-admin");
        page.getByText("Summary").first().waitFor();

        for (String group : new String[] {"Operations", "Management", "Administration"}) {
            assertEquals(1, page.locator("vaadin-side-nav[data-group='" + group + "']").count(), group);
        }

        for (String retired : new String[] {"Work Management", "Analytics"}) {
            assertEquals(0, page.locator("vaadin-side-nav[data-group='" + retired + "']").count(), retired + " is no longer a section");
        }

        assertTrue(expanded(page, "Operations"));
        assertFalse(expanded(page, "Management"));
        assertFalse(expanded(page, "Administration"));
        assertEquals("Main menu", page.locator("[role='navigation']").first().getAttribute("aria-label"));

        // the section label is the toggle
        page.locator("vaadin-side-nav[data-group='Management'] [slot='label']").click();
        page.waitForCondition(() -> expanded(page, "Management"));
        assertTrue(page.locator("vaadin-side-nav[data-group='Management']").getByText("Tasks").count() > 0);
        assertTrue(page.locator("vaadin-side-nav[data-group='Management']").getByText("Patients").count() > 0);

        // the retired entries are gone
        for (String retired : new String[] {"Overview", "Incoming Studies", "My Tasks", "Team Tasks", "Overdue Tasks", "SLA Policies"}) {
            assertEquals(0, page.locator("vaadin-side-nav").getByText(retired, new Locator.GetByTextOptions().setExact(true)).count(), retired);
        }

        // the group labels once rendered dark on the dark drawer (a global rule overrode them): they use the drawer's muted token
        for (String group : new String[] {"Operations", "Management", "Administration"}) {
            assertEquals("rgb(148, 163, 184)", cssOf(page, "vaadin-side-nav[data-group='" + group + "'] [slot='label']", "color"), group);
        }
    }

    @Test
    void openingAPageInACollapsedSectionOpensThatSection() {
        Page page = loginAs("e2e-admin");
        page.navigate(url("/analytics"));
        page.locator("#analytics-cards").waitFor();

        assertTrue(expanded(page, "Administration"), "the section that holds the current page is open");
    }

    @Test
    void administrationOffersWhatEachRoleMayUseAndNothingElse() {
        Page admin = loginAs("e2e-admin");
        admin.getByText("Summary").first().waitFor();
        admin.locator("vaadin-side-nav[data-group='Administration'] [slot='label']").click();
        admin.waitForCondition(() -> expanded(admin, "Administration"));
        Locator adminMenu = admin.locator("vaadin-side-nav[data-group='Administration']");

        assertTrue(adminMenu.getByText("Analytics").count() > 0);
        assertTrue(adminMenu.getByText("Users").count() > 0);
        assertEquals(0, adminMenu.getByText("Notification Routing").count(), "the routing page is retired: Alerts is the workspace");
        assertEquals(0, adminMenu.getByText("System Health").count());

        Page sys = loginAs("e2e-sysonly");
        sys.locator("vaadin-side-nav[data-group='Administration']").waitFor();
        // a system administrator lands on System Health, so the section is already open
        sys.waitForCondition(() -> expanded(sys, "Administration"));
        Locator sysMenu = sys.locator("vaadin-side-nav[data-group='Administration']");

        assertEquals(0, sysMenu.getByText("Notification Routing").count(), "no entry for the retired routing page");
        assertTrue(sysMenu.getByText("Alerts").count() > 0);
        assertTrue(sysMenu.getByText("System Health").count() > 0);
        assertEquals(0, sysMenu.getByText("Analytics").count(), "analytics covers patient cases: administrators only");
        assertEquals(0, sys.locator("vaadin-side-nav[data-group='Operations']").count(), "no patient work for a system administrator alone");
    }

    @Test
    void theOldOverviewAddressesStillForwardToTheSummary() {
        seedCase("OVR1", PatientStatus.PROCESSING);

        Page page = loginAs("e2e-admin");

        for (String old : new String[] {"/operations", "/overview"}) {
            page.navigate(url(old));
            page.locator(".dashboard-metric-card").first().waitFor();
            // the address bar follows the forward a moment after the page renders: wait for it, do not race it
            page.waitForCondition(() -> "/".equals(java.net.URI.create(page.url()).getPath()));
            assertEquals("/", java.net.URI.create(page.url()).getPath(), old + " lands on the summary");
        }

        // 10162026 the Operational Queues section was removed from the Summary for good
        assertEquals(0, page.locator("#queue-grid").count());
        assertEquals(0, page.locator("[data-queue]").count());
        assertEquals(0, page.getByText("Operational Queues").count());
    }

    @Test
    void theOldTaskAddressesForwardToTheUnifiedTasksPageWithTheMatchingScope() {
        Page page = loginAs("e2e-admin");

        page.navigate(url("/tasks/overdue"));
        page.locator("#tasks-scope").waitFor();
        page.waitForURL(u -> java.net.URI.create(u).getPath().equals("/tasks"));
        assertEquals("/tasks", java.net.URI.create(page.url()).getPath());
        assertTrue(java.net.URI.create(page.url()).getQuery().contains("scope=overdue"));
        assertTrue(page.locator("#tasks-scope").innerText().contains("Overdue"), "the scope selector shows the forwarded scope");

        page.navigate(url("/analytics/sla"));
        page.locator("#analytics-cards").waitFor();
        page.waitForURL(u -> java.net.URI.create(u).getPath().equals("/analytics"));
        assertEquals("/analytics", java.net.URI.create(page.url()).getPath());
    }

    // ------------------------------------------------------------ theme

    @Test
    void theThemeSwitchCyclesPersistsAndChangesTheRealColours() {
        Page page = loginAs("e2e-admin");
        page.getByText("Summary").first().waitFor();

        String lightBackground = cssOf(page, "body", "backgroundColor");
        assertEquals("rgb(245, 247, 251)", lightBackground, "light tokens by default");

        Locator toggle = page.locator("#theme-switch-button");
        assertEquals("system", toggle.getAttribute("data-mode"));

        toggle.click(); // light
        page.waitForCondition(() -> "light".equals(toggle.getAttribute("data-mode")));
        assertEquals(null, themeAttribute(page));

        toggle.click(); // dark
        page.waitForCondition(() -> "dark".equals(toggle.getAttribute("data-mode")));

        assertEquals("dark", themeAttribute(page));
        assertEquals("dark", page.evaluate("localStorage.getItem('prism-theme')"));
        assertEquals("rgb(11, 18, 32)", cssOf(page, "body", "backgroundColor"), "the dark background token is applied");
        assertTrue(toggle.getAttribute("aria-label").startsWith("Colour theme: Dark."));

        // a reload keeps the choice, applied before anything is interacted with
        page.reload();
        page.locator("#theme-switch-button").waitFor();
        assertEquals("dark", themeAttribute(page));
        page.waitForCondition(() -> "dark".equals(page.locator("#theme-switch-button").getAttribute("data-mode")));

        page.locator("#theme-switch-button").click(); // back to system
        page.waitForCondition(() -> "system".equals(page.locator("#theme-switch-button").getAttribute("data-mode")));
        assertEquals(null, themeAttribute(page), "this browser prefers light, so following the system means light");
    }

    @Test
    void dialogsAndGridsFollowTheDarkTheme() {
        CaseRecordEntity record = seedCase("DRK1", PatientStatus.UPCOMING);
        Page page = loginAs("e2e-user");
        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.navigate(url("/upcoming"));
        page.getByText("TestpatientDRK1").first().waitFor();

        assertEquals("dark", themeAttribute(page));
        page.getByText("TestpatientDRK1").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");

        // the tab strip of the patient dialog used to be hard-coded white; it now follows the surface token
        assertEquals("rgb(24, 35, 53)", page.evaluate("getComputedStyle(document.querySelector('vaadin-dialog-overlay[opened] vaadin-tabs')).backgroundColor"));
        assertTrue(record.getId() > 0);
    }

    // ------------------------------------------------------------ accessibility

    @Test
    void aSkipLinkIsFirstInTheTabOrderAndMovesFocusToTheMainContent() {
        Page page = loginAs("e2e-user");
        page.getByText("Summary").first().waitFor();

        page.keyboard().press("Tab");
        assertEquals("skip-link", page.evaluate("document.activeElement && document.activeElement.id"));

        page.keyboard().press("Enter");
        page.waitForCondition(() -> Boolean.TRUE.equals(page.evaluate("document.activeElement && document.activeElement.id === 'main-content'")));
        assertEquals("main", page.locator("#main-content").getAttribute("role"));
    }

    @Test
    void iconButtonsAndNavigationCarryNamesAScreenReaderCanRead() {
        Page page = loginAs("e2e-user");
        page.getByText("Summary").first().waitFor();

        assertTrue(page.locator("#notification-bell-button").getAttribute("aria-label").startsWith("Notifications"));
        assertTrue(page.locator("#theme-switch-button").getAttribute("aria-label").startsWith("Colour theme"));
        assertEquals("Menu", page.locator("vaadin-drawer-toggle").getAttribute("aria-label"));
    }

    // ------------------------------------------------------------ roles

    @Test
    void aViewerIsNotOfferedControlsThatWouldBeRefused() {
        seedCase("VWR1", PatientStatus.UPCOMING);

        Page viewer = loginAs("e2e-viewer");
        viewer.navigate(url("/upcoming"));
        viewer.getByText("TestpatientVWR1").first().waitFor();

        assertTrue(viewer.locator("vaadin-button[disabled]").allInnerTexts().contains("Add Patient"), "adding a patient is disabled");
        assertTrue(viewer.locator("vaadin-button[disabled]").allInnerTexts().contains("Mark Received"));

        viewer.getByText("TestpatientVWR1").first().click();
        viewer.waitForSelector("vaadin-dialog-overlay[opened]");
        Locator dialog = overlay(viewer);

        for (String name : new String[] {"Save", "Move Case"}) {
            assertFalse(button(dialog, name).isEnabled(), name + " is disabled for a viewer");
        }

        assertTrue(button(dialog, "Cancel").isEnabled(), "closing still works");
        assertEquals("Your role can read this but not change it.", button(dialog, "Save").getAttribute("title"));
        assertTrue(dialog.locator("vaadin-text-field[readonly]").count() > 0, "fields are read-only");
    }

    @Test
    void aStaffMemberKeepsEveryControl() {
        seedCase("STF1", PatientStatus.UPCOMING);

        Page staff = loginAs("e2e-user");
        staff.navigate(url("/upcoming"));
        staff.getByText("TestpatientSTF1").first().waitFor();

        assertFalse(staff.locator("vaadin-button[disabled]").allInnerTexts().contains("Add Patient"));

        staff.getByText("TestpatientSTF1").first().click();
        staff.waitForSelector("vaadin-dialog-overlay[opened]");

        assertTrue(button(overlay(staff), "Save").isEnabled());
        assertEquals(0, overlay(staff).locator("vaadin-text-field[readonly]").count());
    }

    // ------------------------------------------------------------ friendly error pages

    @Test
    void anAccountWithNoRoleIsToldSoInPlainWordsWithoutTechnicalDetail() {
        Page page = loginAs("e2e-norole");
        page.navigate(url("/"));

        page.locator("#access-denied").waitFor();
        String text = page.locator("#access-denied").innerText();

        assertTrue(text.contains("Your account has no role in Prism yet"));
        assertTrue(text.contains("Ask an administrator"));
        assertNoTechnicalDetail(page);
    }

    @Test
    void aSystemAdministratorWhoReadsNoPatientWorkLandsOnSystemHealthWithTheMenuInView() {
        Page page = loginAs("e2e-sysonly");
        page.navigate(url("/"));

        page.locator("#health-grid").waitFor();
        assertEquals(1, page.locator("vaadin-side-nav[data-group='Administration']").count(), "the Administration section is in view");
        assertTrue(expanded(page, "Administration"), "and it is open, because it holds the current page");
    }

    @Test
    void aSystemAdministratorWhoReadsNoPatientWorkIsToldWhyWhenOpeningAPatientPage() {
        Page page = loginAs("e2e-sysonly");
        page.navigate(url("/upcoming"));

        page.locator("#access-denied").waitFor();
        assertTrue(page.locator("#access-denied").innerText().contains("does not read or change patient records"));
        assertNoTechnicalDetail(page);

        button(page.locator("#access-denied"), "Open System Health").click();
        page.locator("#health-grid").waitFor();
    }

    @Test
    void anUnknownAddressShowsAFriendlyPageAndNeverListsTheApplicationsPages() {
        Page page = loginAs("e2e-admin");
        page.navigate(url("/this/page/does/not/exist"));

        page.locator("#page-not-found").waitFor();
        assertTrue(page.locator("#page-not-found").innerText().contains("This page does not exist"));
        assertNoTechnicalDetail(page);

        String body = page.locator("body").innerText();
        assertFalse(body.contains("manage/audit") || body.contains("incoming-studies") || body.contains("Available routes"),
                "the framework's list of routes must not appear");
    }

    @Test
    void aPageAnAccountMayNotOpenLooksTheSameAsOneThatDoesNotExist() {
        Page page = loginAs("e2e-viewer");
        page.navigate(url("/manage/health"));

        page.locator("#page-not-found").waitFor();
        assertNoTechnicalDetail(page);
    }

    private static void assertNoTechnicalDetail(Page page) {
        String body = page.locator("body").innerText();

        for (String leaked : new String[] {"Exception", "at com.bms", "org.springframework", "Stack", "Caused by", "Could not navigate to", "NotFoundException"}) {
            assertFalse(body.contains(leaked), "the page must not show: " + leaked);
        }
    }

    // ------------------------------------------------------------ the patient workspace

    @Test
    void thePatientWorkspaceHasTheDocumentedSectionsWithThirdPartyProcessingOnItsOwn() {
        seedCase("WRK1", PatientStatus.PROCESSING);

        Page page = loginAs("e2e-user");
        page.navigate(url("/processing"));
        page.getByText("TestpatientWRK1").first().waitFor();
        page.getByText("TestpatientWRK1").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");

        Locator tabs = overlay(page).locator("vaadin-tab");
        java.util.List<String> names = tabs.allInnerTexts().stream().map(String::trim).toList();

        // 10162026 Phase 2.1: Orders (CD and download links) sits next to the patient's files
        assertEquals(java.util.List.of("Overview", "Third-Party Processing", "Issues", "Files", "Orders", "DICOM", "Activity History"), names);

        overlay(page).locator("vaadin-tab", new Locator.LocatorOptions().setHasText("Third-Party Processing")).click();
        overlay(page).getByText("IMEKA").first().waitFor();
    }
}
