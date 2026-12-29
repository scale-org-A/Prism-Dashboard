package com.bms.processing.browser;

import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Phase 2.1 palette in a real browser: one family of colours for sidebar, header, page, cards, borders and selection. */
class UnifiedThemeBrowserTest extends AbstractBrowserTest {

    private static String partBackground(Page page, String host, String part) {
        return (String) page.evaluate("(a) => getComputedStyle(document.querySelector(a[0]).shadowRoot.querySelector('[part~=\"' + a[1] + '\"]')).backgroundColor",
                new Object[] {host, part});
    }

    private static String css(Page page, String selector, String property) {
        return (String) page.evaluate("(a) => getComputedStyle(document.querySelector(a[0]))[a[1]]", new Object[] {selector, property});
    }

    private Page darkSummary() {
        seedCase("THM1", PatientStatus.PROCESSING);
        Page page = loginAs("e2e-admin");
        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.reload();
        page.locator(".dashboard-metric-card").first().waitFor();
        page.waitForCondition(() -> "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));

        return page;
    }

    @Test
    void darkModeUsesOneFamilyOfColoursForShellSurfacesAndSelection() {
        Page page = darkSummary();

        assertEquals("rgb(17, 24, 39)", partBackground(page, "vaadin-app-layout", "drawer"), "sidebar #111827");
        assertEquals("rgb(17, 24, 39)", partBackground(page, "vaadin-app-layout", "navbar"), "header #111827");
        assertEquals("rgb(11, 18, 32)", css(page, "body", "backgroundColor"), "main background #0B1220");
        assertEquals("rgb(24, 35, 53)", css(page, ".dashboard-metric-card", "backgroundColor"), "cards #182335");
        assertEquals("rgb(41, 55, 76)", css(page, ".dashboard-metric-card", "borderTopColor"), "borders #29374C");
        // the highlight fades in (a short transition), so wait for it to settle before reading the colour
        page.waitForCondition(() -> "rgb(30, 61, 90)".equals(page.evaluate("""
                () => getComputedStyle(document.querySelector('vaadin-side-nav-item[current]').shadowRoot.querySelector('[part~="link"]')).backgroundColor
                """)));
        assertEquals("rgb(30, 61, 90)", (String) page.evaluate("""
                () => getComputedStyle(document.querySelector('vaadin-side-nav-item[current]').shadowRoot.querySelector('[part~="link"]')).backgroundColor
                """), "selected navigation #1E3D5A");
        assertEquals("rgb(241, 245, 249)", css(page, "body", "color"), "primary text #F1F5F9");
    }

    @Test
    void theHoverSurfaceAndSecondaryTextFollowThePalette() {
        Page page = darkSummary();

        assertEquals("rgb(148, 163, 184)", css(page, ".dashboard-metric-card vaadin-vertical-layout > span:last-child", "color"), "secondary text #94A3B8");

        page.locator(".dashboard-metric-card").first().hover();
        page.waitForTimeout(250);

        String hover = (String) page.evaluate("getComputedStyle(document.documentElement).getPropertyValue('--prism-surface-hover').trim()");
        assertEquals("#243247", hover, "hover surface #243247");
        assertEquals("#3b82f6", ((String) page.evaluate("getComputedStyle(document.documentElement).getPropertyValue('--prism-accent').trim()")), "accent #3B82F6");
    }

    @Test
    void lightModeIsStillAvailableAndKeepsTheSameSidebarFamily() {
        seedCase("THM2", PatientStatus.PROCESSING);
        Page page = loginAs("e2e-admin");
        page.evaluate("localStorage.setItem('prism-theme','light')");
        page.reload();
        page.locator(".dashboard-metric-card").first().waitFor();

        assertEquals("rgb(245, 247, 251)", css(page, "body", "backgroundColor"), "light page");
        assertEquals("rgb(255, 255, 255)", css(page, ".dashboard-metric-card", "backgroundColor"), "light cards");
        assertEquals("rgb(255, 255, 255)", partBackground(page, "vaadin-app-layout", "navbar"), "light header");
        assertEquals("rgb(17, 24, 39)", partBackground(page, "vaadin-app-layout", "drawer"), "the sidebar is the same slate in both themes");
    }

    @Test
    void theUsersThemeChoiceSurvivesAReload() {
        Page page = darkSummary();

        page.reload();
        page.locator(".dashboard-metric-card").first().waitFor();

        assertEquals("dark", page.evaluate("document.documentElement.getAttribute('theme')"));
        assertEquals("rgb(11, 18, 32)", css(page, "body", "backgroundColor"));
    }

    @Test
    void dialogsAndTablesUseTheSameSurfaces() {
        seedCase("THM3", PatientStatus.UPCOMING);
        Page page = loginAs("e2e-user");
        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.navigate(url("/upcoming"));
        page.getByText("TestpatientTHM3").first().waitFor();

        assertEquals("rgb(24, 35, 53)", css(page, "vaadin-grid", "backgroundColor"), "tables sit on the card surface");

        page.getByText("TestpatientTHM3").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");

        assertEquals("rgb(24, 35, 53)", (String) page.evaluate("""
                () => getComputedStyle(document.querySelector('vaadin-dialog-overlay[opened]').shadowRoot.querySelector('[part~="content"]')).backgroundColor
                """), "dialogs sit on the card surface");
    }
}
