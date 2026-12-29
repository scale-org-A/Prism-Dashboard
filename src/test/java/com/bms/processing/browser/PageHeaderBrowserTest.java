package com.bms.processing.browser;

import com.microsoft.playwright.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10192026 Every page opens with one title and nothing between the title and the content: no descriptive paragraph, the same type size,
 * spacing and colour on every page, readable in the light and in the dark theme. Guidance that is still worth having sits behind a small
 * information button next to the title, not in the page.
 */
class PageHeaderBrowserTest extends AbstractBrowserTest {

    /** path, expected title, whether the page keeps guidance behind the information button */
    record PageCase(String path, String title, boolean help) {
    }

    private static final Map<String, List<PageCase>> PAGES = new LinkedHashMap<>();

    static {
        PAGES.put("e2e-admin", List.of(
                new PageCase("/", "Summary", false),
                new PageCase("/upcoming", "Upcoming", true),
                new PageCase("/processing", "Processing", false),
                new PageCase("/processed", "Processed", false),
                new PageCase("/completed", "Completed", false),
                new PageCase("/errors", "Errors", false),
                new PageCase("/tasks", "Tasks", false),
                new PageCase("/notifications", "Notifications", true),
                new PageCase("/manage/alerts", "Alerts", true),
                new PageCase("/analytics", "Analytics", true),
                new PageCase("/manage/patients", "Patient Manager", false),
                new PageCase("/manage/sites", "Site Manager", false),
                new PageCase("/manage/users", "User Manager", false),
                new PageCase("/manage/audit", "Audit Log", false),
                new PageCase("/manage/dicom", "DICOM Configuration", false),
                new PageCase("/manage/sla", "SLA Policies", true)));
        PAGES.put("e2e-sysonly", List.of(
                new PageCase("/manage/health", "System Health", true),
                new PageCase("/manage/discovery", "Study Discovery", true)));
    }

    @Autowired FakeKeycloakAdminClient keycloak;

    @BeforeEach
    void usersPageNeedsTheStandIn() {
        keycloak.reset();
        keycloak.configured = true;
    }

    @AfterEach
    void putTheStandInBack() {
        keycloak.reset();
    }

    private static final String INSPECT = """
            () => {
              const main = document.querySelector('#main-content') || document.body;
              const out = {};
              const headers = main.querySelectorAll('.prism-page-header');
              out.headers = headers.length;
              out.titles = main.querySelectorAll('h2.prism-page-title').length;
              const h = headers[0];
              if (!h) { return out; }
              const t = h.querySelector('h2.prism-page-title');
              out.title = t ? t.textContent.trim() : null;
              const ts = getComputedStyle(t);
              out.fontSize = ts.fontSize;
              out.fontWeight = ts.fontWeight;
              out.color = ts.color;
              out.marginBottom = getComputedStyle(h).marginBottom;
              out.overflows = h.scrollWidth > h.clientWidth + 1;
              let el = t, bg = 'rgba(0, 0, 0, 0)';
              while (el) {
                const b = getComputedStyle(el).backgroundColor;
                if (b && b !== 'rgba(0, 0, 0, 0)' && b !== 'transparent') { bg = b; break; }
                el = el.parentElement;
              }
              out.background = bg;
              let next = h.nextElementSibling;
              while (next && (next.hidden || getComputedStyle(next).display === 'none')) { next = next.nextElementSibling; }
              const text = next ? next.textContent.trim() : '';
              const bare = next && (['P', 'SPAN', 'H3', 'H4'].includes(next.tagName) || (next.tagName === 'DIV' && next.children.length === 0));
              out.proseAfterTitle = !!(bare && text.length >= 20);
              out.nextClass = next ? next.className : '';
              out.legacySubtitle = !!main.querySelector('.nc-subtitle, .nc-header');
              const help = h.querySelectorAll('.prism-page-header__help');
              out.help = help.length;
              out.helpLabel = help.length ? help[0].getAttribute('aria-label') : null;
              return out;
            }
            """;

    private static double luminance(int r, int g, int b) {
        double[] c = {r / 255.0, g / 255.0, b / 255.0};

        for (int i = 0; i < 3; i++) {
            c[i] = c[i] <= 0.03928 ? c[i] / 12.92 : Math.pow((c[i] + 0.055) / 1.055, 2.4);
        }

        return 0.2126 * c[0] + 0.7152 * c[1] + 0.0722 * c[2];
    }

    private static int[] rgb(String css) {
        Matcher m = Pattern.compile("rgba?\\((\\d+),\\s*(\\d+),\\s*(\\d+)").matcher(css);
        assertTrue(m.find(), "not a colour: " + css);

        return new int[] {Integer.parseInt(m.group(1)), Integer.parseInt(m.group(2)), Integer.parseInt(m.group(3))};
    }

    private static double contrast(String foreground, String background) {
        int[] f = rgb(foreground);
        int[] b = rgb(background);
        double l1 = luminance(f[0], f[1], f[2]);
        double l2 = luminance(b[0], b[1], b[2]);

        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    @SuppressWarnings("unchecked")
    private List<String> problemsOn(String theme, String user, List<PageCase> pages) {
        List<String> problems = new ArrayList<>();
        Page page = loginAs(user);
        page.evaluate("localStorage.setItem('prism-theme','" + theme + "')");

        for (PageCase p : pages) {
            page.navigate(url(p.path()));
            page.waitForSelector(".prism-page-header");

            if (!theme.equals(page.evaluate("document.documentElement.getAttribute('theme')"))) {
                page.reload();
                page.waitForSelector(".prism-page-header");
            }

            Map<String, Object> r = (Map<String, Object>) page.evaluate(INSPECT);
            String where = theme + " " + p.path();

            if (!Integer.valueOf(1).equals(r.get("headers"))) {
                problems.add(where + ": " + r.get("headers") + " page headers");
                continue;
            }

            if (!Integer.valueOf(1).equals(r.get("titles"))) {
                problems.add(where + ": " + r.get("titles") + " page titles");
            }

            if (!p.title().equals(r.get("title"))) {
                problems.add(where + ": title is '" + r.get("title") + "', expected '" + p.title() + "'");
            }

            if (Boolean.TRUE.equals(r.get("proseAfterTitle"))) {
                problems.add(where + ": a descriptive paragraph still sits under the title (" + r.get("nextClass") + ")");
            }

            if (Boolean.TRUE.equals(r.get("legacySubtitle"))) {
                problems.add(where + ": the old subtitle markup is still on the page");
            }

            if (Boolean.TRUE.equals(r.get("overflows"))) {
                problems.add(where + ": the header overflows its row");
            }

            // one type scale and one spacing for every page
            if (!"32px".equals(r.get("fontSize")) || !"700".equals(String.valueOf(r.get("fontWeight")))) {
                problems.add(where + ": title is " + r.get("fontSize") + "/" + r.get("fontWeight") + ", expected 32px/700");
            }

            if (!"12px".equals(r.get("marginBottom"))) {
                problems.add(where + ": space under the header is " + r.get("marginBottom") + ", expected 12px");
            }

            double ratio = contrast((String) r.get("color"), (String) r.get("background"));

            if (ratio < 4.5) {
                problems.add(where + ": the title is hard to read, contrast " + String.format("%.2f", ratio));
            }

            int helpButtons = ((Number) r.get("help")).intValue();

            if (p.help() && helpButtons != 1) {
                problems.add(where + ": expected one information button, found " + helpButtons);
            } else if (!p.help() && helpButtons != 0) {
                problems.add(where + ": unexpected information button");
            } else if (p.help() && !("About " + p.title()).equals(r.get("helpLabel"))) {
                problems.add(where + ": the information button is labelled '" + r.get("helpLabel") + "'");
            }
        }

        return problems;
    }

    @Test
    void everyPageHasOneTitleAndNoDescriptionUnderItInTheLightTheme() {
        List<String> problems = new ArrayList<>();
        PAGES.forEach((user, pages) -> problems.addAll(problemsOn("light", user, pages)));

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void everyPageHasOneTitleAndNoDescriptionUnderItInTheDarkTheme() {
        List<String> problems = new ArrayList<>();
        PAGES.forEach((user, pages) -> problems.addAll(problemsOn("dark", user, pages)));

        assertTrue(problems.isEmpty(), String.join("\n", problems));
    }

    @Test
    void theTitleColourFollowsTheTheme() {
        Page page = loginAs("e2e-admin");

        page.evaluate("localStorage.setItem('prism-theme','light')");
        page.navigate(url("/processing"));
        page.waitForSelector(".prism-page-title");
        assertEquals("rgb(15, 23, 42)", page.evaluate("getComputedStyle(document.querySelector('.prism-page-title')).color"));

        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.reload();
        page.waitForSelector(".prism-page-title");
        page.waitForCondition(() -> "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));
        assertEquals("rgb(255, 255, 255)", page.evaluate("getComputedStyle(document.querySelector('.prism-page-title')).color"));
    }

    // ------------------------------------------------------------------ what moved out of the page stays one hover away

    private String helpTextOf(Page page, String path) {
        page.navigate(url(path));
        page.waitForSelector(".prism-page-header__help");
        page.locator(".prism-page-header__help").hover();
        page.waitForSelector("vaadin-tooltip-overlay[opened]");

        return page.locator("vaadin-tooltip-overlay[opened]").innerText();
    }

    @Test
    void theGuidanceThatUsedToSitUnderATitleIsInTheTooltipNextToIt() {
        Page page = loginAs("e2e-admin");

        assertTrue(helpTextOf(page, "/analytics").contains("never estimated"), "how the figures are worked out");
        page.mouse().move(0, 0);
        assertTrue(helpTextOf(page, "/upcoming").contains("not yet verified"), "a study in the archive is not yet verified");
        page.mouse().move(0, 0);
        assertTrue(helpTextOf(page, "/notifications").contains("never contain patient details"), "notifications carry no patient details");
        page.mouse().move(0, 0);
        assertTrue(helpTextOf(page, "/manage/alerts").contains("Decide who is told what"), "what Alerts is for");
    }

    @Test
    void theInformationButtonIsReachableAndAnnouncedWithoutAMouse() {
        Page page = loginAs("e2e-admin");
        page.navigate(url("/analytics"));
        page.waitForSelector(".prism-page-header__help");

        assertEquals("About Analytics", page.locator(".prism-page-header__help").getAttribute("aria-label"));

        // reached the way a keyboard user reaches it: Tab until the button has focus (a script's focus() is not keyboard focus)
        page.keyboard().press("Tab");
        page.keyboard().press("Enter"); // "Skip to main content": past the menu, to the page
        for (int i = 0; i < 6 && !Boolean.TRUE.equals(page.evaluate(
                "document.activeElement && document.activeElement.classList.contains('prism-page-header__help')")); i++) {
            page.keyboard().press("Tab");
        }

        assertTrue(Boolean.TRUE.equals(page.evaluate(
                "document.activeElement && document.activeElement.classList.contains('prism-page-header__help')")),
                "the information button can be reached with Tab");
        page.waitForSelector("vaadin-tooltip-overlay[opened]");

        assertTrue(page.locator("vaadin-tooltip-overlay[opened]").innerText().contains("never estimated"));
    }

    @Test
    void thePageDoesNotScrollSidewaysBecauseOfTheHeaderOnANarrowScreen() {
        Page page = loginAs("e2e-admin");
        page.setViewportSize(390, 800);

        for (String path : List.of("/manage/alerts", "/upcoming", "/tasks", "/manage/users")) {
            page.navigate(url(path));
            page.waitForSelector(".prism-page-header");

            assertEquals(Boolean.FALSE, page.evaluate("""
                    () => { const h = document.querySelector('.prism-page-header'); return h.getBoundingClientRect().right > window.innerWidth + 1; }
                    """), path + ": the header must fit the screen");
        }
    }
}
