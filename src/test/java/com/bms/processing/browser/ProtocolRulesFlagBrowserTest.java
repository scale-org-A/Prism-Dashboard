package com.bms.processing.browser;

import com.microsoft.playwright.Page;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Protocol Rules while its feature switch is off (the shipped default): nobody sees it in the menu, an administrator
 * included, and its address answers "not found". The switched-on behaviour is covered by ProtocolValidationBrowserTest, which
 * starts the application with {@code prism.features.protocol-rules.enabled=true}.
 */
class ProtocolRulesFlagBrowserTest extends AbstractBrowserTest {

    @Test
    void noRoleSeesProtocolRulesInTheMenu() {
        for (String who : new String[] {"e2e-admin", "e2e-sysadmin", "e2e-sysonly", "e2e-user", "e2e-viewer", "e2e-bms", "e2e-prism"}) {
            Page page = loginAs(who);
            page.locator("vaadin-side-nav").first().waitFor();

            assertEquals(0, page.locator("vaadin-side-nav-item:has-text('Protocol Rules')").count(), who + " must not be offered Protocol Rules");
            assertEquals(0, page.locator("vaadin-side-nav-item[path='manage/protocols']").count(), who);
        }
    }

    @Test
    void theAdministrationSectionStillListsTheOtherEntriesWithoutAGap() {
        Page page = loginAs("e2e-admin");
        page.locator("vaadin-side-nav[data-group='Administration']").waitFor();

        String text = page.locator("vaadin-side-nav[data-group='Administration']").textContent();
        assertTrue(text.contains("Users") && text.contains("Analytics"), text);

        // no item is an empty placeholder
        assertEquals(0, ((Number) page.evaluate("""
                Array.from(document.querySelectorAll('vaadin-side-nav[data-group="Administration"] vaadin-side-nav-item'))
                    .filter(i => i.textContent.trim() === '').length
                """)).intValue());
    }

    @Test
    void theAddressAnswersNotFoundForAdministratorsAndEveryoneElse() {
        for (String who : new String[] {"e2e-admin", "e2e-sysadmin", "e2e-user", "e2e-viewer"}) {
            Page page = loginAs(who);
            page.navigate(url("/manage/protocols"));
            page.locator("#page-not-found").waitFor();

            assertEquals(0, page.locator("#protocol-rule-add").count(), who + " must not reach the rules page");
            assertEquals(0, page.locator("#protocol-rules-grid").count());
        }
    }

    @Test
    void protocolDataIsNotTouchedBySwitchingTheFeatureOff() {
        // the tables, and so every rule already saved, stay in place
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.tables where table_name = 'protocol_rule'", Integer.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from information_schema.tables where table_name = 'protocol_requirement'", Integer.class));
    }
}
