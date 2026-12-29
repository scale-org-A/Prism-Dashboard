package com.bms.processing.browser;

import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Alerts (the administration workspace, formerly called Notification Center) in a real browser, as a non-technical administrator uses it: build a rule with the guided
 * editor, see who would be told before switching it on, copy, switch and delete it, build groups and templates with their safeguards,
 * follow the emails, and find the same screens usable in the dark theme and with the keyboard. Nothing is sent: the mail host is
 * unreachable and EmailService is a mock.
 */
class NotificationCenterBrowserTest extends AbstractBrowserTest {

    @BeforeEach
    void clean() {
        for (String table : new String[] {"email_delivery_attempt", "email_outbox", "notification_rule_hit", "user_notification", "notification_recipient_ref",
                "notification_rule", "notification_recipient_group", "notification_template"}) {
            jdbc.update("delete from " + table);
        }

        jdbc.update("delete from notification");
    }

    // ------------------------------------------------------------ helpers

    private Page center(String user) {
        // people appear in the pickers once they have signed in
        loginAs("e2e-user");
        loginAs("e2e-prism");

        Page page = loginAs(user);
        page.navigate(url("/manage/alerts"));
        page.locator("#nc-tab-rules").waitFor();

        return page;
    }

    private static Locator dialog(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    /** Types into a combo box and takes the first match with the keyboard, which is also how a keyboard user does it. */
    private static void pick(Locator combo, String text) {
        Locator input = combo.locator("input");
        input.click();
        input.fill(text);

        Page page = combo.page();
        Locator item = page.locator("vaadin-combo-box-item").filter(new Locator.FilterOptions().setHasText(text)).first();
        item.waitFor();
        item.click();
    }

    /** The database reaches a state a moment after the screen says so: wait for it instead of reading it at once. */
    private int awaitCount(String sql, int expected, Object... args) {
        int last = -1;

        for (int i = 0; i < 150; i++) {
            last = jdbc.queryForObject(sql, Integer.class, args);

            if (last == expected) {
                return last;
            }

            try {
                Thread.sleep(100);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }

        assertEquals(expected, last, sql);

        return last;
    }

    private static void choose(Page page, Locator select, String itemText) {
        select.click();
        page.locator("vaadin-select-overlay[opened]").waitFor();
        page.locator("vaadin-select-overlay[opened] vaadin-select-item").filter(new Locator.FilterOptions().setHasText(itemText)).first().click();
        page.locator("vaadin-select-overlay[opened]").waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN));
    }

    private void waitForToast(Page page, String text) {
        page.locator("vaadin-notification-card").getByText(text).first().waitFor();
    }

    private void next(Page page) {
        page.locator("#nc-next").click();
    }

    /** Builds "when a case is completed, tell E2E user in the app" through the guided editor and stops on the review step. */
    private void fillSimpleRule(Page page, String name) {
        page.locator("#nc-create-rule").click();
        Locator d = dialog(page);
        d.locator("#nc-rule-name input").fill(name);
        next(page);
        pick(d.locator("#nc-rule-trigger"), "Case completed");
        next(page);
        pick(d.locator(".nc-recipient-person:visible"), "E2E user");
        d.locator(".nc-recipient-add:visible").click();
        next(page);
        next(page);
        next(page); // the Content step (10202026)
    }

    // ------------------------------------------------------------ rules

    @Test
    void anAdministratorBuildsARuleWithTheGuidedEditorSeesWhoWouldBeToldAndSwitchesItOn() {
        Page page = center("e2e-admin");

        assertTrue(page.locator("#nc-rule-empty").innerText().contains("No notification rules yet"), "a clean start says what a rule is");

        fillSimpleRule(page, "Tell the user about completed cases");
        Locator review = dialog(page).locator("#nc-review");

        review.waitFor();
        String text = review.innerText();
        assertTrue(text.contains("When \"Case completed\", tell E2E user in the app."), text);
        assertTrue(text.contains("Today this reaches 1 signed-in person"), text);
        assertTrue(text.contains("Everything is in order"), text);

        dialog(page).locator("#nc-rule-enable").click();
        button(dialog(page), "Save and switch on").click();
        waitForToast(page, "Rule saved and switched on.");

        Locator row = page.locator("#nc-rule-grid").getByText("Tell the user about completed cases").first();
        row.waitFor();

        awaitCount("select count(*) from notification_rule where enabled = true and trigger_code = 'CASE_COMPLETED' and deliver_in_app = true", 1);
        assertEquals(1, jdbc.queryForObject("select count(*) from notification_recipient_ref where owner_type = 'RULE' and kind = 'USER'", Integer.class));
        assertEquals("1", page.locator("#nc-stat-on .nc-stat__value").innerText().trim());
        assertTrue(jdbc.queryForObject("select count(*) from audit_event where event_type = 'NOTIFICATION_RULE_CHANGED'", Integer.class) >= 1, "the change is audited");
    }

    @Test
    void theReviewStepNamesWhatIsMissingAndAnIncompleteRuleCanStillBeSavedOffButNotSwitchedOn() {
        Page page = center("e2e-admin");

        page.locator("#nc-create-rule").click();
        Locator d = dialog(page);

        next(page); // no name yet
        d.locator("#nc-rule-name[invalid]").waitFor(); // the name is asked for

        d.locator("#nc-rule-name input").fill("Unfinished rule");
        next(page);
        pick(d.locator("#nc-rule-trigger"), "Order ready for BMS");
        next(page);
        next(page);
        next(page);
        next(page); // the Content step (10202026)

        String text = d.locator("#nc-review").innerText();
        assertTrue(text.contains("Choose who receives it."), text);

        button(d, "Save (rule stays off)").click();
        waitForToast(page, "Rule saved. It is off until you switch it on.");

        // switching it on is refused with the reasons, and offers the editor
        page.locator("#nc-rule-grid").getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName("Switch on Unfinished rule")).click();
        dialog(page).getByText("cannot be switched on yet").first().waitFor();
        assertTrue(dialog(page).innerText().contains("Choose who receives it."));
        assertEquals(0, jdbc.queryForObject("select count(*) from notification_rule where enabled = true", Integer.class));
    }

    @Test
    void aRuleIsEditedCopiedSwitchedOffAndDeletedWithAConfirmation() {
        Page page = center("e2e-admin");

        fillSimpleRule(page, "Original rule");
        dialog(page).locator("#nc-rule-enable").click();
        button(dialog(page), "Save and switch on").click();
        waitForToast(page, "Rule saved and switched on.");
        page.locator("#nc-rule-grid").getByText("Original rule").first().waitFor();

        // copy: created off, with its own name
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Duplicate Original rule")).click();
        waitForToast(page, "A copy was created. It is off until you switch it on.");
        page.locator("#nc-rule-grid").getByText("Copy of Original rule").first().waitFor();
        awaitCount("select count(*) from notification_rule where name = 'Copy of Original rule' and enabled = false", 1);

        // edit: rename
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Edit Original rule")).click();
        Locator d = dialog(page);
        d.locator("#nc-rule-name input").fill("Renamed rule");
        for (int i = 0; i < 5; i++) {
            next(page);
        }
        button(d, "Save and switch on").click();
        waitForToast(page, "Rule saved and switched on.");
        awaitCount("select count(*) from notification_rule where name = 'Renamed rule' and enabled = true", 1);

        // switch off
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Switch off Renamed rule")).click();
        waitForToast(page, "Rule switched off.");
        awaitCount("select count(*) from notification_rule where name = 'Renamed rule' and enabled = false", 1);

        // delete: asks first, and Cancel keeps it
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete Renamed rule")).click();
        page.locator("vaadin-confirm-dialog-overlay").getByText("Delete \"Renamed rule\"?").first().waitFor();
        button(page.locator("vaadin-confirm-dialog-overlay"), "Cancel").click();
        assertEquals(1, jdbc.queryForObject("select count(*) from notification_rule where name = 'Renamed rule'", Integer.class));

        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete Renamed rule")).click();
        button(page.locator("vaadin-confirm-dialog-overlay"), "Delete rule").click();
        waitForToast(page, "Rule deleted.");
        awaitCount("select count(*) from notification_rule where name = 'Renamed rule'", 0);
    }

    @Test
    void searchAndFiltersNarrowTheRuleList() {
        jdbc.update("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, deliver_email, created_at, updated_at, version) "
                + "values ('Alpha order alert', 'ORDER_CREATED', true, true, false, now(), now(), 0), "
                + "('Beta completed mail', 'CASE_COMPLETED', false, false, true, now(), now(), 0)");

        Page page = center("e2e-admin");
        page.locator("#nc-rule-grid").getByText("Alpha order alert").first().waitFor();

        page.locator("#nc-rule-search input").fill("beta");
        page.locator("#nc-rule-grid").getByText("Alpha order alert").first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN));
        page.locator("#nc-rule-grid").getByText("Beta completed mail").first().waitFor();

        page.locator("#nc-rule-search input").fill("");
        choose(page, page.locator("#nc-rule-filter-status"), "On");
        page.locator("#nc-rule-grid").getByText("Beta completed mail").first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN));
        page.locator("#nc-rule-grid").getByText("Alpha order alert").first().waitFor();

        choose(page, page.locator("#nc-rule-filter-status"), "All");
        choose(page, page.locator("#nc-rule-filter-channel"), "Email");
        page.locator("#nc-rule-grid").getByText("Alpha order alert").first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN));
        page.locator("#nc-rule-grid").getByText("Beta completed mail").first().waitFor();
    }

    @Test
    void aRuleThatFiredShowsItsHistoryAndWhatBecameOfItsEmails() {
        Long rule = jdbc.queryForObject("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, deliver_email, created_at, updated_at, version, last_triggered_at) "
                + "values ('Busy rule', 'CASE_COMPLETED', true, true, true, now(), now(), 0, now()) returning id", Long.class);
        Long n = jdbc.queryForObject("insert into notification (category, severity, title, created_at) values ('CASE_COMPLETED', 'INFO', 'A case was completed', now()) returning id", Long.class);
        jdbc.update("insert into notification_rule_hit (rule_id, notification_id, matched_at, unreached_count) values (?, ?, now(), 2)", rule, n);
        jdbc.update("insert into email_outbox (to_addresses, subject, body, status, attempts, next_attempt_at, created_at, rule_id, last_error_type) "
                + "values ('someone@example.test', 'Prism: Case completed', 'Generic', 'FAILED', 8, now(), now(), ?, 'jakarta.mail.MessagingException')", rule);

        Page page = center("e2e-admin");
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("History of Busy rule")).click();

        Locator d = dialog(page);
        d.locator("#nc-history-summary").waitFor();

        assertTrue(d.locator("#nc-history-summary").innerText().contains("1 failed"), d.locator("#nc-history-summary").innerText());
        d.locator("#nc-history-grid").getByText("2 could not be reached").first().waitFor();
        d.locator("#nc-history-emails").getByText("jakarta.mail.MessagingException").first().waitFor();
        assertFalse(d.innerText().contains("someone@example.test"), "addresses are not shown in the history");
    }

    // ------------------------------------------------------------ recipients and groups

    @Test
    void aRecipientGroupIsBuiltShowsWhoItReachesAndIsGuardedWhileARuleUsesIt() {
        Page page = center("e2e-admin");
        page.locator("#nc-tab-recipients").click();
        page.locator("#nc-group-create").waitFor();

        assertTrue(page.locator("#nc-group-empty").innerText().contains("No recipient groups yet"));

        page.locator("#nc-group-create").click();
        Locator d = dialog(page);
        d.locator("#nc-group-name input").fill("Prism leads");
        pick(d.locator(".nc-recipient-person:visible"), "E2E prism");
        d.locator(".nc-recipient-add:visible").click();

        d.locator("#nc-group-who").getByText("Today this reaches 1 signed-in person").first().waitFor();

        // an outside address is accepted for email only, and a bad one is refused in words
        choose(page, d.locator(".nc-recipient-kind"), "An outside email address");
        d.locator(".nc-recipient-address:visible input").fill("partner@example.test");
        d.locator(".nc-recipient-add:visible").click();
        d.locator(".nc-chip--outside").first().waitFor(); // outside recipients are marked

        button(d, "Save group").click();
        waitForToast(page, "Group saved.");
        page.locator("#nc-group-grid").getByText("Prism leads").first().waitFor();

        Long groupId = jdbc.queryForObject("select id from notification_recipient_group where name = 'Prism leads'", Long.class);
        awaitCount("select count(*) from notification_recipient_ref where owner_type = 'GROUP' and owner_id = ?", 2, groupId);

        // a rule that uses it makes deleting it a choice, not an accident
        jdbc.update("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, created_at, updated_at, version) values ('Uses the group', 'CASE_COMPLETED', false, true, now(), now(), 0)");
        Long ruleId = jdbc.queryForObject("select id from notification_rule where name = 'Uses the group'", Long.class);
        jdbc.update("insert into notification_recipient_ref (owner_type, owner_id, kind, ref_value) values ('RULE', ?, 'GROUP', ?)", ruleId, String.valueOf(groupId));
        jdbc.update("insert into notification_recipient_group (name, active, created_at, updated_at, version) values ('Backup group', true, now(), now(), 0)");

        page.reload();
        page.locator("#nc-tab-recipients").click();
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete Prism leads")).click();
        dialog(page).getByText("is in use").first().waitFor();
        assertTrue(dialog(page).innerText().contains("Uses the group"), dialog(page).innerText());

        button(dialog(page), "Move and delete").click(); // nothing chosen to move them to
        assertEquals(1, jdbc.queryForObject("select count(*) from notification_recipient_group where name = 'Prism leads'", Integer.class), "refused without a target");

        pick(dialog(page).locator("#nc-group-move-to"), "Backup group");
        button(dialog(page), "Move and delete").click();
        waitForToast(page, "Moved and deleted.");

        awaitCount("select count(*) from notification_recipient_group where name = 'Prism leads'", 0);
        awaitCount("select count(*) from notification_recipient_ref where owner_type = 'RULE' and owner_id = ? and ref_value = (select cast(id as varchar) from notification_recipient_group where name = 'Backup group')",
                1, ruleId); // the rule now names the other group
    }

    @Test
    void thePeopleListShowsOrganizationRolesAndWhetherSomeoneCanBeReached() {
        Page page = center("e2e-admin");
        page.locator("#nc-tab-recipients").click();

        page.locator("#nc-people-grid").getByText("E2E prism").first().waitFor();
        page.locator("#nc-people-search input").fill("prism");

        Locator grid = page.locator("#nc-people-grid");
        grid.getByText("E2E prism").first().waitFor();
        assertTrue(grid.innerText().contains("PRISM"), grid.innerText());
        assertTrue(grid.innerText().contains("Email on file"));
    }

    // ------------------------------------------------------------ templates

    @Test
    void aTemplateIsWrittenWithALivePreviewRefusesUnsafeTextAndIsGuardedWhileARuleUsesIt() {
        Page page = center("e2e-admin");
        page.locator("#nc-tab-templates").click();
        page.locator("#nc-template-create").waitFor();

        page.locator("#nc-template-create").click();
        Locator d = dialog(page);
        d.locator("#nc-template-name input").fill("Browser template");
        d.locator("#nc-template-subject input").fill("Prism: {{event}}");
        d.locator("#nc-template-body textarea").fill("{{event}} at {{site}}.\nOpen {{link}}\n<b>bold</b> {{nope}}");

        Locator preview = d.locator("#nc-template-preview");
        preview.getByText("Subject: Prism: Case completed").first().waitFor();
        assertTrue(preview.innerText().contains("Example Imaging Center"), "sample data, never a real patient");
        assertTrue(preview.innerText().contains("contains HTML"), preview.innerText());
        assertTrue(preview.innerText().contains("{{nope}} is not a known placeholder"), preview.innerText());
        assertEquals(0, preview.locator("b").count(), "typed markup is shown as text, never run");

        button(d, "Save template").click();
        assertEquals(0, jdbc.queryForObject("select count(*) from notification_template where name = 'Browser template'", Integer.class), "unsafe text is not saved");

        d.locator("#nc-template-body textarea").fill("{{event}} at {{site}}.\nOpen {{link}}");
        preview.getByText("contains HTML").first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.HIDDEN)); // the preview has followed the new text
        button(d, "Save template").click();
        waitForToast(page, "Template saved.");
        page.locator("#nc-template-grid").getByText("Browser template").first().waitFor();

        // a rule uses it: it cannot simply be deleted
        Long templateId = jdbc.queryForObject("select id from notification_template where name = 'Browser template'", Long.class);
        jdbc.update("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, deliver_email, template_id, created_at, updated_at, version) "
                + "values ('Mail rule', 'CASE_COMPLETED', false, true, true, ?, now(), now(), 0)", templateId);
        jdbc.update("insert into notification_template (name, subject, body, active, created_at, updated_at, version) values ('Replacement', 'Prism: {{event}}', 'Body {{site}}', true, now(), now(), 0)");

        page.reload();
        page.locator("#nc-tab-templates").click();
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Delete Browser template")).click();
        dialog(page).getByText("is in use").first().waitFor();
        assertTrue(dialog(page).innerText().contains("Mail rule"));

        pick(dialog(page).locator("#nc-template-move-to"), "Replacement");
        button(dialog(page), "Move rules and delete").click();
        waitForToast(page, "The rules were moved and the template deleted.");

        awaitCount("select count(*) from notification_template where name = 'Browser template'", 0);
        assertEquals("Replacement", jdbc.queryForObject("select t.name from notification_rule r join notification_template t on t.id = r.template_id where r.name = 'Mail rule'", String.class));
    }

    @Test
    void aTestEmailGoesOnlyToTheAdministratorsOwnAddress() {
        jdbc.update("insert into notification_template (name, subject, body, active, created_at, updated_at, version) values ('Tested', 'Prism: {{event}}', 'Body {{site}}', true, now(), now(), 0)");

        Page page = center("e2e-admin");
        page.locator("#nc-tab-templates").click();
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Edit Tested")).click();

        Locator d = dialog(page);
        assertEquals("e2e-admin@example.test", d.locator("#nc-template-test-to input").inputValue(), "prefilled with the administrator's own address");

        d.locator("#nc-template-test-send").click();
        waitForToast(page, "Test email queued.");
        assertEquals("e2e-admin@example.test", jdbc.queryForObject("select to_addresses from email_outbox where subject like '[TEST]%'", String.class));

        d.locator("#nc-template-test-to input").fill("stranger@example.test");
        d.locator("#nc-template-test-send").click();
        page.locator("vaadin-notification-card").getByText("can only be sent to your own address").first().waitFor();
        assertEquals(1, jdbc.queryForObject("select count(*) from email_outbox", Integer.class), "nothing went to the stranger");
    }

    // ------------------------------------------------------------ delivery

    @Test
    void theDeliveryTabShowsAFailedEmailItsAttemptsAndOffersRetryAndCancel() {
        Long rule = jdbc.queryForObject("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, created_at, updated_at, version) "
                + "values ('Sender', 'CASE_COMPLETED', true, true, now(), now(), 0) returning id", Long.class);
        Long mail = jdbc.queryForObject("insert into email_outbox (to_addresses, subject, body, status, attempts, next_attempt_at, created_at, rule_id, last_error_type) "
                + "values ('x@example.test', 'Prism: failing email', 'Generic', 'FAILED', 2, now(), now(), ?, 'java.net.ConnectException') returning id", Long.class, rule);
        jdbc.update("insert into email_delivery_attempt (outbox_id, attempt_no, attempted_at, outcome, error_type) values (?, 1, now(), 'FAILED', 'java.net.ConnectException'), (?, 2, now(), 'FAILED', 'java.net.ConnectException')", mail, mail);

        Page page = center("e2e-admin");
        page.locator("#nc-tab-delivery").click();

        Locator grid = page.locator("#nc-delivery-grid");
        grid.getByText("Prism: failing email").first().waitFor();
        assertTrue(grid.innerText().contains("Sender"), "the rule that queued it is named");
        assertFalse(grid.innerText().contains("x@example.test"), "addresses are not shown");

        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Attempts for this email")).click();
        dialog(page).locator("#nc-attempt-grid").getByText("java.net.ConnectException").first().waitFor();
        button(dialog(page), "Close").click();

        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Retry this email")).click();
        waitForToast(page, "Queued for another try.");
        assertEquals("PENDING", jdbc.queryForObject("select status from email_outbox where id = ?", String.class, mail));
        assertEquals(0, jdbc.queryForObject("select attempts from email_outbox where id = ?", Integer.class, mail));
    }

    // ------------------------------------------------------------ who may use it

    @Test
    void ordinaryUsersAndViewersCannotOpenTheCenterAndASystemAdministratorCan() {
        for (String who : List.of("e2e-user", "e2e-viewer")) {
            Page page = loginAs(who);
            page.navigate(url("/manage/alerts"));

            assertFalse(appears(page, "#nc-tab-rules"), who + " must not reach Alerts");
        }

        Page sys = loginAs("e2e-sysadmin");
        sys.navigate(url("/manage/alerts"));
        assertTrue(appears(sys, "#nc-tab-rules"), "a system administrator manages notifications");

        Page admin = loginAs("e2e-admin");
        admin.navigate(url("/manage/alerts"));
        assertTrue(appears(admin, "#nc-tab-rules"));
    }

    @Test
    void theEarlierEmailSetupIsAdministeredInsideDeliveryWithoutShowingAnyAddress() {
        jdbc.update("delete from notification_recipient where group_name in ('CASE_COMPLETED', 'CASE_ERROR')");
        jdbc.update("insert into notification_recipient (id, enabled, email_address, group_name, recipient_type) values (9001, true, 'earlier.one@example.test', 'CASE_COMPLETED', 'TO')");
        jdbc.update("insert into notification_recipient (id, enabled, email_address, group_name, recipient_type) values (9002, true, 'earlier.two@example.test', 'CASE_COMPLETED', 'CC')");
        jdbc.update("insert into notification_recipient (id, enabled, email_address, group_name, recipient_type) values (9003, true, 'earlier.err@example.test', 'CASE_ERROR', 'TO')");

        try {
            Page page = center("e2e-admin");

            // there is no separate page and no header button any more
            assertEquals(0, page.locator("#nc-legacy-link").count());

            page.locator("#nc-tab-delivery").click();
            page.locator("#nc-earlier-details > [slot=summary]").click();
            page.locator("#nc-earlier-grid").waitFor();
            page.locator("#nc-earlier-grid vaadin-grid-cell-content").filter(new com.microsoft.playwright.Locator.FilterOptions().setHasText("Case completed")).first().waitFor();

            String text = page.locator("#nc-earlier-setup").innerText();

            assertTrue(text.contains("Case completed") && text.contains("2 of 2"), text);
            assertFalse(text.contains("example.test"), "addresses are never shown");

            // an event with no automation trigger cannot be converted, but its emails can be stopped
            page.locator("#nc-earlier-grid vaadin-grid-cell-content").filter(new com.microsoft.playwright.Locator.FilterOptions().setHasText("Error reported")).first().waitFor();

            // convert Case completed into a rule: created switched off, recipients carried over
            page.locator("#nc-earlier-grid .earlier-convert:not([disabled])").first().click();
            page.getByText("A rule was made for").first().waitFor();

            assertEquals(1, jdbc.queryForObject("select count(*) from notification_rule where name = 'Earlier email setup: Case completed' and enabled = false "
                    + "and deliver_email = true and deliver_in_app = false", Integer.class));
            assertEquals(2, jdbc.queryForObject("select count(*) from notification_recipient_ref r join notification_rule n on n.id = r.owner_id and r.owner_type = 'RULE' "
                    + "where n.name = 'Earlier email setup: Case completed' and r.kind = 'EXTERNAL_EMAIL'", Integer.class));
            assertEquals(2, jdbc.queryForObject("select count(*) from notification_recipient where group_name = 'CASE_COMPLETED' and enabled = true", Integer.class),
                    "converting leaves the earlier emails exactly as they were until the rule is switched on");

            // stop the error emails
            page.locator("#nc-earlier-grid .earlier-off").last().click();
            page.locator("vaadin-confirm-dialog-overlay[opened]").getByRole(com.microsoft.playwright.options.AriaRole.BUTTON, new com.microsoft.playwright.Locator.GetByRoleOptions().setName("Stop these emails").setExact(true)).click();
            page.getByText("The earlier emails for this event were stopped.").first().waitFor();
        } finally {
            jdbc.update("delete from notification_recipient where id in (9001, 9002, 9003)");
            jdbc.update("delete from notification_recipient_ref where owner_type = 'RULE' and owner_id in (select id from notification_rule where name like 'Earlier email setup:%')");
            jdbc.update("delete from notification_rule where name like 'Earlier email setup:%'");
        }
    }

    // ------------------------------------------------------------ theme and keyboard

    @Test
    void theCenterFollowsTheDarkThemeWithReadableSurfaces() {
        jdbc.update("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, created_at, updated_at, version) values ('Dark rule', 'CASE_COMPLETED', true, true, now(), now(), 0)");

        Page page = loginAs("e2e-admin");
        page.evaluate("localStorage.setItem('prism-theme','dark')");
        page.navigate(url("/manage/alerts"));
        page.locator("#nc-tab-rules").waitFor();
        page.waitForCondition(() -> "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));

        assertEquals("rgb(24, 35, 53)", page.locator("#nc-stats .nc-stat").first().evaluate("e => getComputedStyle(e).backgroundColor", null), "cards use the dark surface");
        assertEquals("rgb(255, 255, 255)", page.locator("#nc-stats .nc-stat__value").first().evaluate("e => getComputedStyle(e).color", null), "figures use the strong text colour");

        page.locator("#nc-create-rule").click();
        Locator d = dialog(page);
        d.locator("#nc-rule-name").waitFor();
        assertEquals("rgb(255, 255, 255)", d.locator(".nc-step--current").evaluate("e => getComputedStyle(e).color", null), "the current step is readable on the primary colour");

        // contrast of the muted text on the card surface in the dark theme
        double ratio = ((Number) page.evaluate("""
                () => {
                    const lum = c => { const v = c.match(/\\d+/g).slice(0, 3).map(Number).map(x => { x /= 255; return x <= 0.03928 ? x / 12.92 : Math.pow((x + 0.055) / 1.055, 2.4); });
                                       return 0.2126 * v[0] + 0.7152 * v[1] + 0.0722 * v[2]; };
                    const fg = getComputedStyle(document.querySelector('#nc-stats .nc-stat__label')).color;
                    const bg = getComputedStyle(document.querySelector('#nc-stats .nc-stat')).backgroundColor;
                    const a = lum(fg), b = lum(bg);
                    return (Math.max(a, b) + 0.05) / (Math.min(a, b) + 0.05);
                }
                """)).doubleValue();
        assertTrue(ratio >= 4.5, "muted text on a card needs 4.5:1 in the dark theme, got " + ratio);
    }

    @Test
    void theEditorCanBeUsedWithTheKeyboardAloneAndFocusFollowsTheSteps() {
        Page page = center("e2e-admin");

        page.locator("#nc-create-rule").focus();
        page.keyboard().press("Enter");

        Locator d = dialog(page);
        d.locator("#nc-rule-name input").waitFor();
        page.waitForCondition(() -> Boolean.TRUE.equals(page.evaluate("document.activeElement && document.activeElement.closest('#nc-rule-name') !== null")));

        page.keyboard().type("Keyboard rule");
        page.locator("#nc-next").focus();
        page.keyboard().press("Enter");

        page.waitForCondition(() -> Boolean.TRUE.equals(page.evaluate("document.activeElement && document.activeElement.closest('#nc-rule-trigger') !== null")));
        assertEquals("step", d.locator(".nc-step--current").getAttribute("aria-current"), "the current step is announced");
        assertTrue(d.locator(".nc-step--current").innerText().startsWith("2."));

        page.keyboard().press("Escape");
        page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 0);
        assertNotNull(page.locator("#nc-create-rule"));
        assertEquals(0, jdbc.queryForObject("select count(*) from notification_rule", Integer.class), "closing the editor saves nothing");
    }

    // ------------------------------------------------------------ responsive

    @Test
    void everySectionAndTheEditorFitDesktopTabletAndPhoneScreensWithoutSidewaysScroll() {
        jdbc.update("insert into notification_rule (name, description, trigger_code, enabled, deliver_in_app, created_at, updated_at, version) "
                + "values ('A rule with a fairly long name so that a narrow screen has to wrap it somewhere', 'And a description too', 'CASE_COMPLETED', true, true, now(), now(), 0)");

        Page page = center("e2e-admin");

        for (int[] size : new int[][] {{1920, 1080}, {1366, 768}, {1024, 768}, {768, 1024}, {390, 844}}) {
            page.setViewportSize(size[0], size[1]);
            page.waitForTimeout(300);
            String at = size[0] + "x" + size[1];

            for (String tab : List.of("#nc-tab-rules", "#nc-tab-recipients", "#nc-tab-templates", "#nc-tab-delivery")) {
                page.locator(tab).click();
                page.waitForTimeout(250);

                double scroll = ((Number) page.evaluate("document.documentElement.scrollWidth")).doubleValue();
                assertTrue(scroll <= size[0] + 1, at + " " + tab + ": the page must not scroll sideways as a whole (" + scroll + ")");
            }

            // the editor stays inside the screen and its buttons can be reached
            page.locator("#nc-tab-rules").click();
            page.locator("#nc-create-rule").click();
            Locator d = dialog(page);
            d.locator("#nc-rule-name").waitFor();

            double[] box = box(d.locator("#nc-next"));
            assertTrue(box[0] >= 0 && box[0] + box[2] <= size[0] + 1, at + ": the Next button is inside the screen " + java.util.Arrays.toString(box));
            assertTrue(box[1] >= 0 && box[1] + box[3] <= size[1] + 1, at + ": and above the bottom edge " + java.util.Arrays.toString(box));

            page.keyboard().press("Escape");
            page.waitForCondition(() -> page.locator("vaadin-dialog-overlay[opened]").count() == 0);
        }
    }

    private static double[] box(Locator element) {
        @SuppressWarnings("unchecked")
        java.util.Map<String, Object> r = (java.util.Map<String, Object>) element.evaluate("e => { const b = e.getBoundingClientRect(); return {x: b.x, y: b.y, w: b.width, h: b.height}; }", null);

        return new double[] {((Number) r.get("x")).doubleValue(), ((Number) r.get("y")).doubleValue(), ((Number) r.get("w")).doubleValue(), ((Number) r.get("h")).doubleValue()};
    }

    private static boolean appears(Page page, String selector) {

        try {
            page.locator(selector).waitFor(new Locator.WaitForOptions().setTimeout(5_000));

            return true;
        } catch (com.microsoft.playwright.PlaywrightException ex) {
            return false;
        }
    }
}
