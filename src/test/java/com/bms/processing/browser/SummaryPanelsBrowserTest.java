package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.1 refinement, Summary panels in a real browser: the three top panels are 320px high and aligned, the four workflow
 * panels are 280px high, long content scrolls inside the card (table headers stay), an empty panel keeps its size and says
 * so, and none of it changes with the window size, the theme or the person's customization.
 */
class SummaryPanelsBrowserTest extends AbstractBrowserTest {

    private static final List<String> TOP = List.of("Needs Attention", "Processing", "Recent Activity");
    private static final List<String> LOWER = List.of("Upcoming", "Errors", "Processed", "Completed (Last 30 Days)");

    @AfterEach
    void leaveNothingBehind() {
        // hundreds of seeded cases would push other test classes' patients out of the first rows of their lists
        emptyDatabase();
    }

    @BeforeEach
    void emptyDatabase() {
        // disposable database: the panels are measured empty first, then full
        jdbc.update("truncate table case_record cascade");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from user_dashboard_preference");
    }

    private static Locator panel(Page page, String name) {
        return page.locator(".prism-panel[data-panel=\"" + name + "\"]");
    }

    private static double height(Page page, String name) {
        return ((Number) panel(page, name).evaluate("e => e.getBoundingClientRect().height", null)).doubleValue();
    }

    private static double top(Page page, String name) {
        return ((Number) panel(page, name).evaluate("e => Math.round(e.getBoundingClientRect().top)", null)).doubleValue();
    }

    private static double bottom(Page page, String name) {
        return ((Number) panel(page, name).evaluate("e => Math.round(e.getBoundingClientRect().bottom)", null)).doubleValue();
    }

    private void seedFull() {
        for (int i = 0; i < 30; i++) {
            String n = String.format("%02d", i);
            seedCase("UP" + n, PatientStatus.UPCOMING);
            seedCase("PR" + n, PatientStatus.PROCESSING);
            seedCase("PD" + n, PatientStatus.PROCESSED);
            CaseRecordEntity blocked = seedCase("ER" + n, PatientStatus.PROCESSING);
            jdbc.update("insert into case_issue (case_record_id, issue_source, issue_type, status, blocking, title, description, created_at) "
                    + "values (?, 'OTHER', 'MISSING_DATA', 'ACTIVE', true, 'Synthetic blocker', 'Synthetic description', now())", blocked.getId());

            CaseRecordEntity done = seedCase("CM" + n, PatientStatus.COMPLETED);
            jdbc.update("update case_record set completed_date = now() where id = ?", done.getId());
            jdbc.update("insert into audit_event (case_record_id, event_type, message, created_by, created_at, timeline_event) "
                    + "values (null, 'CASE_COMPLETED', ?, 'e2e', now(), false)", "Synthetic activity " + n);
        }
    }

    private Page summary(String user) {
        Page page = loginAs(user);
        page.locator(".prism-panel").first().waitFor();

        return page;
    }

    private void assertSizes(Page page, String at) {
        for (String name : TOP) {
            assertEquals(320, height(page, name), 1, at + ": " + name + " is 320px high");
        }

        for (String name : LOWER) {
            if (panel(page, name).count() > 0) {
                assertEquals(280, height(page, name), 1, at + ": " + name + " is 280px high");
            }
        }
    }

    /** The card has its fixed size AND the table in it fills the card: not taller than it (clipped) and not collapsed to nothing. */
    private void assertTablesFillTheirCardWithoutOverflowOrCollapse(Page page, String at) {
        for (String name : List.of("Needs Attention", "Processing", "Upcoming", "Errors", "Processed", "Completed (Last 30 Days)")) {
            Locator grid = panel(page, name).locator("vaadin-grid");
            grid.waitFor();

            @SuppressWarnings("unchecked")
            Map<String, Object> m = (Map<String, Object>) panel(page, name).evaluate("p => { const g = p.querySelector('vaadin-grid').getBoundingClientRect(); const r = p.getBoundingClientRect(); return {gt: g.top, gb: g.bottom, gh: g.height, pt: r.top, pb: r.bottom}; }", null);

            double gridBottom = ((Number) m.get("gb")).doubleValue();
            double panelBottom = ((Number) m.get("pb")).doubleValue();
            double gridHeight = ((Number) m.get("gh")).doubleValue();

            assertTrue(gridBottom <= panelBottom + 1, at + ": the table in " + name + " is clipped by its card " + m);
            assertTrue(gridHeight >= 120, at + ": the table in " + name + " collapsed " + m);
        }
    }

    // ------------------------------------------------------------ sizes

    @Test
    void emptyPanelsKeepTheSameSizeAndShowACleanMessage() {
        Page page = summary("e2e-admin");

        assertSizes(page, "empty");

        for (String name : List.of("Needs Attention", "Processing", "Recent Activity", "Upcoming", "Errors", "Processed", "Completed (Last 30 Days)")) {
            assertEquals("true", panel(page, name).getAttribute("data-empty"), name + " is marked empty");
            assertEquals(1, panel(page, name).locator(".prism-panel__empty").count(), name + " shows its empty message");
            assertEquals(0, panel(page, name).locator("vaadin-grid").count(), name + " draws no empty table");
        }

        assertTrue(panel(page, "Needs Attention").innerText().contains("Nothing needs attention right now."));
        assertTrue(panel(page, "Recent Activity").innerText().contains("No recent activity yet."));
    }

    @Test
    void fullPanelsHaveTheSameSizeAsEmptyOnesAndAlign() {
        seedFull();
        Page page = summary("e2e-admin");
        page.setViewportSize(2560, 1440);
        page.waitForTimeout(300);

        assertSizes(page, "full");
        assertTablesFillTheirCardWithoutOverflowOrCollapse(page, "full");

        // all three top panels sit in one row and share their top and bottom edge
        assertEquals(top(page, "Needs Attention"), top(page, "Processing"), 1);
        assertEquals(top(page, "Processing"), top(page, "Recent Activity"), 1);
        assertEquals(bottom(page, "Needs Attention"), bottom(page, "Recent Activity"), 1);

        for (String name : TOP) {
            assertEquals(0, panel(page, name).locator(":scope[data-empty]").count(), name + " has content");
        }
    }

    @Test
    void longContentScrollsInsideTheCardAndTheHeaderStaysVisible() {
        seedFull();
        Page page = summary("e2e-admin");

        // the Processing table is taller than its card, so the table scrolls, not the page
        Locator grid = panel(page, "Processing").locator("vaadin-grid");
        grid.waitFor();
        Map<String, Object> m = scrollMetrics(grid);
        assertTrue(((Number) m.get("scrollHeight")).doubleValue() > ((Number) m.get("clientHeight")).doubleValue() + 20, "the table has more rows than fit " + m);

        // scrolled to the end, the header row is still inside the card
        grid.evaluate("g => { g.shadowRoot.getElementById('table').scrollTop = 100000; }", null);
        page.waitForTimeout(300);
        double headerTop = ((Number) grid.evaluate("g => g.shadowRoot.querySelector('[part~=\"header-cell\"]').getBoundingClientRect().top", null)).doubleValue();
        double panelTop = top(page, "Processing");
        double panelBottom = bottom(page, "Processing");
        assertTrue(headerTop >= panelTop && headerTop < panelBottom, "the header row stays in view: " + headerTop + " in " + panelTop + ".." + panelBottom);

        // the activity feed scrolls in its body and the card title does not move
        Locator body = panel(page, "Recent Activity").locator(".prism-panel__body");
        Map<String, Object> feed = scrollMetrics(body);
        assertTrue(((Number) feed.get("scrollHeight")).doubleValue() > ((Number) feed.get("clientHeight")).doubleValue() + 20, "the feed has more rows than fit " + feed);
        // a person scrolls it with the mouse wheel: a box that only clips would not move
        body.scrollIntoViewIfNeeded();
        body.hover();
        page.mouse().wheel(0, 300);
        page.waitForTimeout(300);
        assertTrue(((Number) body.evaluate("e => e.scrollTop", null)).doubleValue() > 0, "the feed scrolls inside its card");
        body.evaluate("e => { e.scrollTop = 0; }", null);

        String titleBefore = (String) panel(page, "Recent Activity").locator(".prism-panel__title").evaluate("e => String(Math.round(e.getBoundingClientRect().top))", null);
        body.evaluate("e => { e.scrollTop = 100000; }", null);
        page.waitForTimeout(200);
        assertEquals(titleBefore, panel(page, "Recent Activity").locator(".prism-panel__title").evaluate("e => String(Math.round(e.getBoundingClientRect().top))", null),
                "the card title stays where it is while the feed scrolls");

        // and a long feed does not make the Summary taller than a short one
        double tall = shellHeight(page);
        jdbc.update("delete from audit_event where message not in ('Synthetic activity 00', 'Synthetic activity 01', 'Synthetic activity 02')");
        page.reload();
        page.locator(".prism-panel").first().waitFor();
        assertEquals(tall, shellHeight(page), 1, "the activity panel never grows the page");
    }

    private static double shellHeight(Page page) {
        return ((Number) page.locator(".summary-shell").evaluate("e => e.getBoundingClientRect().height", null)).doubleValue();
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> scrollMetrics(Locator element) {
        return (Map<String, Object>) element.evaluate("""
                e => {
                    const t = e.shadowRoot && e.shadowRoot.getElementById('table') ? e.shadowRoot.getElementById('table') : e;
                    return { scrollHeight: t.scrollHeight, clientHeight: t.clientHeight };
                }
                """, null);
    }

    // ------------------------------------------------------------ window sizes, theme, customization

    @Test
    void theSizesHoldAtDesktopTabletAndPhoneWidthsWithoutSidewaysScroll() {
        seedFull();
        Page page = summary("e2e-admin");

        for (int[] size : new int[][] {{3440, 1440}, {1920, 1080}, {1366, 768}, {1024, 768}, {390, 844}}) {
            page.setViewportSize(size[0], size[1]);
            page.waitForTimeout(300);
            String at = size[0] + "x" + size[1];

            assertSizes(page, at);
            assertTrue(((Number) page.evaluate("document.documentElement.scrollWidth")).doubleValue() <= size[0] + 1, at + ": no sideways scroll");

            for (String name : TOP) {
                double width = ((Number) panel(page, name).evaluate("e => e.getBoundingClientRect().width", null)).doubleValue();
                assertTrue(width <= size[0], at + ": " + name + " fits the screen");
            }
        }
    }

    @Test
    void darkModeKeepsTheSizesAndUsesTheDarkSurface() {
        seedFull();
        Page page = loginAs("e2e-admin");
        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.reload();
        page.locator(".prism-panel").first().waitFor();
        page.waitForCondition(() -> "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));

        assertSizes(page, "dark");
        assertEquals("rgb(24, 35, 53)", panel(page, "Processing").evaluate("e => getComputedStyle(e).backgroundColor", null), "cards #182335");
        assertEquals("rgb(41, 55, 76)", panel(page, "Processing").evaluate("e => getComputedStyle(e).borderTopColor", null), "borders #29374C");
    }

    @Test
    void theLowerPanelsAreEqualInHeightInOneAndInTwoColumns() {
        seedFull();
        jdbc.update("insert into user_dashboard_preference (created_at, keycloak_user_id, preferences, schema_version, updated_at) "
                        + "values (now(), ?, ?, 1, now())",
                E2eSecurityConfiguration.subjectOf("e2e-user"),
                "{\"version\":1,\"lowerLayout\":\"TWO_COLUMN\",\"lowerOrder\":[\"UPCOMING\",\"ERRORS\",\"PROCESSED\",\"COMPLETED\"],\"hidden\":[]}");

        Page two = summary("e2e-user");
        two.setViewportSize(2560, 1440);
        two.waitForTimeout(300);
        assertSizes(two, "two columns");
        assertEquals(top(two, "Upcoming"), top(two, "Errors"), 1, "two panels share a row");
        assertEquals(bottom(two, "Upcoming"), bottom(two, "Errors"), 1, "and a row's panels end together");

        Page one = summary("e2e-admin");
        assertSizes(one, "one column");
    }

    @Test
    void hidingAWidgetKeepsTheOthersAtTheirSizeAndTheChoiceSurvivesAReload() {
        seedFull();
        Page page = summary("e2e-admin");

        page.getByText("Customize").first().click();
        page.locator("vaadin-dialog-overlay[opened]").last().getByLabel("Recent Activity").uncheck();
        page.locator("vaadin-dialog-overlay[opened]").last().getByRole(com.microsoft.playwright.options.AriaRole.BUTTON,
                new Locator.GetByRoleOptions().setName("Save").setExact(true)).click();
        page.waitForTimeout(1000);
        page.reload();
        page.locator(".prism-panel").first().waitFor();

        assertEquals(0, panel(page, "Recent Activity").count(), "hidden stays hidden");
        assertEquals(320, height(page, "Needs Attention"), 1);
        assertEquals(320, height(page, "Processing"), 1);
        assertFalse(panel(page, "Upcoming").count() == 0, "the lower panels are still there");
    }

    // ------------------------------------------------------------ interactions

    @Test
    void clickingAPatientRowInAPanelStillOpensTheQuickView() {
        seedCase("ROW1", PatientStatus.PROCESSING);
        Page page = summary("e2e-admin");

        panel(page, "Processing").locator("vaadin-grid-cell-content").getByText("TestpatientROW1").first().click();
        page.getByText("Patient Details").first().waitFor();
    }
}
