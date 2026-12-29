package com.bms.processing.browser;

import com.microsoft.playwright.Page;
import com.microsoft.playwright.assertions.PlaywrightAssertions;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertTrue;

class SmokeBrowserTest extends AbstractBrowserTest {

    @Test
    void anAdministratorCanSignInAndSeeTheDashboardShell() {
        Page page = loginAs("e2e-admin");

        PlaywrightAssertions.assertThat(page.locator("vaadin-app-layout")).isVisible();
        assertTrue(page.content().contains("Upcoming"), "the navigation is rendered");
    }

    @Test
    void anAnonymousVisitorIsSentToTheLoginPage() {
        Page page = anonymousPage();

        page.navigate(url("/upcoming"));

        assertTrue(page.url().contains("/e2e-login"), "unauthenticated requests are redirected, was: " + page.url());
    }
}
