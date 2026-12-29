package com.bms.processing.browser;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage F in a real browser: system health for system administrators. */
class SystemHealthBrowserTest extends AbstractBrowserTest {

    @BeforeEach
    void clean() {
        jdbc.update("delete from health_check_result");
        // the components themselves are registered when the application starts; put them back to their defaults
        jdbc.update("update health_component set last_checked_at = null, last_status = null, last_status_since = null, last_latency_ms = null, "
                + "last_message = null, consecutive_failures = 0, incident_open = false, enabled = (kind not in ('KEYCLOAK','SMTP','DISCOVERY_ENDPOINT','DICOM_ECHO')), "
                + "interval_seconds = 300, notify_after_failures = 2");
    }

    private static boolean appears(Page page, String selector) {
        try {
            page.locator(selector).waitFor(new Locator.WaitForOptions().setTimeout(5_000));

            return true;
        } catch (com.microsoft.playwright.PlaywrightException ex) {
            return false;
        }
    }

    private Page openHealth() {
        Page page = loginAs("e2e-sysadmin");
        page.navigate(url("/manage/health"));
        page.locator("#health-grid").waitFor();

        return page;
    }

    private static Locator details(Page page, String key) {
        return page.locator("vaadin-button[data-key='" + key + "']");
    }

    // ------------------------------------------------------------ the page

    @Test
    void theHierarchyShowsEveryComponentAndCheckingEverythingFillsInWhatIsKnown() {
        Page page = openHealth();
        page.getByText("PostgreSQL database").first().waitFor();

        assertTrue(page.locator("#health-summary").innerText().contains("Not monitored"));
        assertTrue(page.locator("#health-grid").getByText("Organization").count() > 0);

        page.locator("#health-check-all").click();
        page.getByText("with problems.").first().waitFor();

        assertEquals("HEALTHY", jdbc.queryForObject("select last_status from health_component where component_key = 'database'", String.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from health_check_result r join health_component c on c.id = r.component_id where c.component_key = 'database'", Integer.class));
        page.locator("#health-grid").getByText("Healthy").first().waitFor();
    }

    @Test
    void componentsThatContactAnotherSystemAreSwitchedOffAndNothingWasChecked() {
        Page page = openHealth();
        page.getByText("Mail server").first().waitFor();

        assertEquals(false, jdbc.queryForObject("select enabled from health_component where component_key = 'smtp'", Boolean.class));
        assertEquals(false, jdbc.queryForObject("select enabled from health_component where component_key = 'keycloak'", Boolean.class));
        assertTrue(page.locator("#health-grid").getByText("Not monitored").count() > 0);

        page.locator("#health-check-all").click();
        page.getByText("with problems.").first().waitFor();

        assertEquals(0, jdbc.queryForObject("select count(*) from health_check_result r join health_component c on c.id = r.component_id where c.component_key in ('smtp','keycloak')", Integer.class),
                "a switched-off component was not contacted by 'check all'");
    }

    @Test
    void anAdministratorTurnsOnTheMailCheckAndAnUntestableServerIsUnknownNotHealthy() {
        Page page = openHealth();
        page.getByText("Mail server").first().waitFor();

        details(page, "smtp").click();
        page.locator("#health-enabled").waitFor();
        page.locator("#health-enabled").click();
        page.locator("#health-save").click();
        page.getByText("Saved.").first().waitFor();

        assertEquals(true, jdbc.queryForObject("select enabled from health_component where component_key = 'smtp'", Boolean.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'CONFIG_CHANGED' and message like 'Health monitoring of%'", Integer.class));

        details(page, "smtp").click();
        page.locator("#health-check-now").click();
        page.getByText("Checked: Unknown.").first().waitFor();

        // no mail credentials exist in the test environment: the honest answer is "unknown", never "healthy"
        assertEquals("UNKNOWN", jdbc.queryForObject("select last_status from health_component where component_key = 'smtp'", String.class));
        assertTrue(jdbc.queryForObject("select last_message from health_component where component_key = 'smtp'", String.class).contains("No mail credentials"));
    }

    @Test
    void nonsenseConfigurationIsRefusedWithAMessageAndNothingIsChanged() {
        Page page = openHealth();
        page.getByText("Application").first().waitFor();

        details(page, "application").click();
        page.getByLabel("Check every (seconds)").fill("5");
        page.locator("#health-save").click();

        page.getByText("Check every between 15 seconds and 24 hours.").first().waitFor();
        assertEquals(300, jdbc.queryForObject("select interval_seconds from health_component where component_key = 'application'", Integer.class));
    }

    @Test
    void checkingOneComponentShowsItsHistory() {
        Page page = openHealth();
        page.getByText("PostgreSQL database").first().waitFor();

        details(page, "database").click();
        page.locator("#health-check-now").click();
        page.getByText("Checked: Healthy.").first().waitFor();

        page.locator("#health-history").getByText("Healthy").first().waitFor();
        assertEquals(1, jdbc.queryForObject("select count(*) from health_check_result", Integer.class));
    }

    // ------------------------------------------------------------ who may see it

    @Test
    void onlySystemAdministratorsCanOpenTheHealthPage() {
        for (String who : new String[] {"e2e-admin", "e2e-user", "e2e-viewer"}) {
            Page page = loginAs(who);
            page.navigate(url("/manage/health"));

            assertFalse(appears(page, "#health-grid"), who + " must not reach system health");
        }

        Page sys = loginAs("e2e-sysadmin");
        sys.navigate(url("/manage/health"));
        assertTrue(appears(sys, "#health-grid"));
    }
}
