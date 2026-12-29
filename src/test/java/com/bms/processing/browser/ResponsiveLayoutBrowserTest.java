package com.bms.processing.browser;

import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.1 layout in a real browser, at the four desktop sizes the project supports (1366x768, 1920x1080, 2560x1440,
 * 3440x1440) and at tablet and phone sizes. The page must use the width it is given, never scroll sideways as a whole, and
 * keep cards at a readable width.
 */
class ResponsiveLayoutBrowserTest extends AbstractBrowserTest {

    private static final int[][] DESKTOPS = {{1366, 768}, {1920, 1080}, {2560, 1440}, {3440, 1440}};

    @SuppressWarnings("unchecked")
    private static Map<String, Object> measure(Page page) {
        return (Map<String, Object>) page.evaluate("""
                () => {
                    const main = document.getElementById('main-content');
                    const cards = Array.from(document.querySelectorAll('.dashboard-metric-card')).map(c => c.getBoundingClientRect().width);
                    const shell = document.querySelector('.summary-shell') || main;
                    return {
                        inner: window.innerWidth,
                        pageScroll: document.documentElement.scrollWidth,
                        main: main ? main.getBoundingClientRect().width : 0,
                        shell: shell ? shell.getBoundingClientRect().width : 0,
                        widestCard: cards.length ? Math.max(...cards) : 0,
                        cardCount: cards.length
                    };
                }
                """);
    }

    private static double num(Map<String, Object> m, String key) {
        return ((Number) m.get(key)).doubleValue();
    }

    private void seed() {
        seedCase("RSP1", PatientStatus.UPCOMING);
        seedCase("RSP2", PatientStatus.PROCESSING);
        seedCase("RSP3", PatientStatus.PROCESSED);
    }

    @Test
    void theSummaryFillsTheWidthAtEveryDesktopSizeWithoutSidewaysScrollOrOverwideCards() {
        seed();
        Page page = loginAs("e2e-admin");
        page.locator(".dashboard-metric-card").first().waitFor();

        for (int[] size : DESKTOPS) {
            page.setViewportSize(size[0], size[1]);
            page.waitForTimeout(300);
            Map<String, Object> m = measure(page);
            String at = size[0] + "x" + size[1];

            assertTrue(num(m, "pageScroll") <= num(m, "inner") + 1, at + ": the page must not scroll sideways as a whole " + m);
            // the drawer takes at most ~360px; the rest is the page (no fixed maximum width)
            assertTrue(num(m, "main") >= num(m, "inner") - 380, at + ": the content fills the space beside the menu " + m);
            assertTrue(num(m, "shell") >= num(m, "main") * 0.95, at + ": the dashboard fills its content area " + m);
            assertTrue(num(m, "cardCount") > 0, at + ": the summary cards are drawn");
            assertTrue(num(m, "widestCard") <= 640, at + ": a summary card stays readable instead of stretching " + m);
        }
    }

    @Test
    void ultrawideScreensShowMoreCardsPerRowNotWiderCards() {
        seed();
        Page page = loginAs("e2e-admin");
        page.locator(".prism-widget-grid > *").first().waitFor();

        page.setViewportSize(1366, 768);
        page.waitForTimeout(300);
        double narrowWidget = ((Number) page.evaluate("Math.min(...Array.from(document.querySelectorAll('.prism-widget-grid > *')).map(c => c.getBoundingClientRect().width))")).doubleValue();
        int narrowRow = columnsOfFirstRow(page);

        page.setViewportSize(3440, 1440);
        page.waitForTimeout(300);
        int wideRow = columnsOfFirstRow(page);

        assertTrue(wideRow > narrowRow, "an ultrawide screen fits more widgets in a row (" + narrowRow + " -> " + wideRow + ")");
        assertTrue(narrowWidget >= 240, "a widget never shrinks below a readable width: " + narrowWidget);
    }

    /** How many of the Summary's widgets (Needs Attention, Processing, Recent Activity) share the first row. */
    private static int columnsOfFirstRow(Page page) {
        return ((Number) page.evaluate("""
                () => {
                    const tops = Array.from(document.querySelectorAll('.prism-widget-grid > *')).map(c => Math.round(c.getBoundingClientRect().top));
                    return tops.filter(t => t === tops[0]).length;
                }
                """)).intValue();
    }

    @Test
    void theOtherPagesDoNotScrollSidewaysAtAnyDesktopSize() {
        seed();
        Page page = loginAs("e2e-admin");

        for (String path : List.of("/upcoming", "/processing", "/processed", "/completed", "/errors", "/tasks", "/analytics", "/manage/patients")) {
            page.navigate(url(path));
            page.locator("#main-content").waitFor();

            for (int[] size : DESKTOPS) {
                page.setViewportSize(size[0], size[1]);
                page.waitForTimeout(200);

                Map<String, Object> m = measure(page);
                assertTrue(num(m, "pageScroll") <= num(m, "inner") + 1,
                        path + " at " + size[0] + "x" + size[1] + " scrolls sideways as a whole " + m);
            }
        }
    }

    @Test
    void tabletAndPhoneSizesStayUsableWithTheMenuBehindAToggle() {
        seed();
        Page page = loginAs("e2e-admin");
        page.locator(".dashboard-metric-card").first().waitFor();

        for (int[] size : new int[][] {{1024, 768}, {768, 1024}, {390, 844}}) {
            page.setViewportSize(size[0], size[1]);
            page.waitForTimeout(300);
            Map<String, Object> m = measure(page);
            String at = size[0] + "x" + size[1];

            assertTrue(num(m, "pageScroll") <= num(m, "inner") + 1, at + ": no sideways scroll " + m);
            assertTrue(num(m, "widestCard") <= num(m, "inner"), at + ": cards fit the screen " + m);
        }

        // on a phone the menu is hidden until the toggle opens it
        assertEquals(1, page.locator("vaadin-drawer-toggle").count());
        page.locator("vaadin-drawer-toggle").click();
        page.locator("vaadin-side-nav[data-group='Operations']").getByText("Upcoming").first().waitFor();
    }

    @Test
    void longTablesScrollInsideTheirOwnBoxWhenTheyMust() {
        seed();
        Page page = loginAs("e2e-admin");
        page.navigate(url("/analytics"));
        page.locator("#analytics-cards").waitFor();
        page.setViewportSize(390, 844);
        page.waitForTimeout(300);

        Map<String, Object> m = measure(page);

        assertTrue(num(m, "pageScroll") <= num(m, "inner") + 1, "the table scrolls in its own box, not the page " + m);
        assertTrue(((Number) page.evaluate("document.querySelectorAll('.prism-table-wrap').length")).intValue() > 0);
    }
}
