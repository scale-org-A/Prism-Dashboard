package com.bms.processing.browser;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10202026 Editable email and in-app content in Alerts, in a real browser: the rule editor's Content step gives each channel its own words
 * and a live preview, in-app templates have their own limits and a preview shaped like the bell and the Notifications page, a rule keeps
 * both channels' content through edit and copy, and the words reach the notification that is created.
 */
class ChannelContentBrowserTest extends AbstractBrowserTest {

    @Autowired NotificationPublisher publisher;

    @BeforeEach
    void clean() {
        wipe();
    }

    @AfterEach
    void cleanUp() {
        wipe();
    }

    private void wipe() {
        jdbc.update("delete from email_delivery_attempt");
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from notification_rule_hit");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from notification_recipient_ref");
        jdbc.update("delete from notification_rule");
        jdbc.update("delete from notification_recipient_group");
        jdbc.update("delete from notification_template where name not in (select name from notification_template where created_by = 'system')");
    }

    // ------------------------------------------------------------ helpers

    private Page center(String user) {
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

    private static void pick(Locator combo, String text) {
        Locator input = combo.locator("input");
        input.click();
        input.fill(text);

        Locator item = combo.page().locator("vaadin-combo-box-item").filter(new Locator.FilterOptions().setHasText(text)).first();
        item.waitFor();
        item.click();
    }

    /** Ticks a Vaadin checkbox by its input: a click at the middle of a wide checkbox element can land beside its label. */
    private static void tick(Locator scope, String id) {
        scope.locator("#" + id + " input").check(new Locator.CheckOptions().setForce(true));
    }

    private static void next(Page page) {
        page.locator("#nc-next").click();
    }

    private static void toast(Page page, String text) {
        page.locator("vaadin-notification-card").getByText(text).first().waitFor();
    }

    /** Name, event, one recipient, how: in the app and by email; stops on the Content step. */
    private void toContentStep(Page page, String name) {
        page.locator("#nc-create-rule").click();
        Locator d = dialog(page);
        d.locator("#nc-rule-name input").fill(name);
        next(page);
        pick(d.locator("#nc-rule-trigger"), "Case completed");
        next(page);
        pick(d.locator(".nc-recipient-person:visible"), "E2E user");
        d.locator(".nc-recipient-add:visible").click();
        next(page);
        d.locator("#nc-rule-email input").check(new Locator.CheckOptions().setForce(true));
        assertTrue(d.locator("#nc-rule-email input").isChecked(), "email is ticked on the How step");
        next(page);
        d.locator("#nc-content-note").waitFor();
    }

    private void aTemplate(String channel, String name, String subject, String body) {
        jdbc.update("insert into notification_template (name, subject, body, channel, active, created_at, updated_at, version) values (?, ?, ?, ?, true, now(), now(), 0)",
                name, subject, body, channel);
    }

    // ------------------------------------------------------------ the Content step

    @Test
    void theContentStepGivesEachChannelItsOwnWordsWithItsOwnLivePreview() {
        Page page = center("e2e-admin");

        toContentStep(page, "Two channels, two messages");
        Locator d = dialog(page);

        assertTrue(d.locator("#nc-content-email").isVisible(), "email is on, so its content is offered");
        assertTrue(d.locator("#nc-content-inapp").isVisible(), "so is the in-app content");
        assertTrue(d.locator("#nc-inapp-default-note").innerText().contains("keeps the text the event carries"), "no words means the event's own text");

        // the email, in its own words
        tick(d, "nc-rule-email-own");
        d.locator("#nc-rule-email-subject input").fill("New imaging study received");
        d.locator("#nc-rule-email-body textarea").first().fill("A new imaging study has arrived and is awaiting review. Sign in to Prism Dashboard to review the incoming study.");

        // the notification, in different words
        tick(d, "nc-rule-inapp-own");
        d.locator("#nc-rule-inapp-title input").fill("Study received");
        d.locator("#nc-rule-inapp-message textarea").first().fill("A new study is awaiting intake review.");

        d.locator("#nc-content-email-subject-preview").filter(new Locator.FilterOptions().setHasText("Subject: New imaging study received")).waitFor();
        assertTrue(d.locator("#nc-content-email-body-preview").innerText().contains("awaiting review"));

        Locator bell = d.locator("#nc-inapp-preview-bell");
        bell.waitFor();
        assertTrue(bell.innerText().contains("Study received") && bell.innerText().contains("A new study is awaiting intake review."), bell.innerText());
        assertTrue(d.locator("#nc-inapp-preview-page").innerText().contains("Study received"), "and on the Notifications page");
        assertTrue(d.locator("#nc-inapp-preview-bell .severity-badge").isVisible(), "with the severity badge the real notification has");
        assertFalse(d.locator("#nc-content-email").innerText().contains("A new study is awaiting intake review."), "the two channels never share their words");

        next(page); // review
        assertTrue(d.locator("#nc-review-email").innerText().contains("New imaging study received"));
        assertTrue(d.locator("#nc-review-inapp").innerText().contains("Study received"));

        tick(d, "nc-rule-enable");
        button(d, "Save and switch on").click();
        toast(page, "Rule saved and switched on.");

        var row = jdbc.queryForMap("select email_subject_override, email_body_override, in_app_title_override, in_app_message_override, deliver_in_app, deliver_email "
                + "from notification_rule where name = 'Two channels, two messages'");

        assertEquals("New imaging study received", row.get("email_subject_override"));
        assertTrue(row.get("email_body_override").toString().contains("awaiting review"));
        assertEquals("Study received", row.get("in_app_title_override"));
        assertEquals("A new study is awaiting intake review.", row.get("in_app_message_override"));
        assertNotEquals(row.get("email_subject_override"), row.get("in_app_title_override"));
    }

    @Test
    void theContentStepRefusesWhatEachChannelCannotCarryAndSaysWhy() {
        Page page = center("e2e-admin");

        toContentStep(page, "Careful rule");
        Locator d = dialog(page);

        tick(d, "nc-rule-inapp-own");
        d.locator("#nc-rule-inapp-title input").fill("Hello {{patientName}} <b>now</b>");
        d.locator("#nc-rule-inapp-message textarea").first().fill("Open {{link}} or {{nonsense}}");

        Locator problems = d.locator("#nc-content-inapp .nc-problems");
        problems.waitFor();
        String text = problems.innerText();

        assertTrue(text.contains("{{patientName}}") && text.contains("patient information"), text);
        assertTrue(text.contains("HTML"), text);
        assertTrue(text.contains("{{link}}"), text);
        assertTrue(text.contains("not a known placeholder"), text);

        // the same words are held to the email rules in the email section: a patient placeholder is refused there too
        tick(d, "nc-rule-email-own");
        d.locator("#nc-rule-email-subject input").fill("For {{patientName}}");
        d.locator("#nc-content-email .nc-problems").waitFor();
        assertTrue(d.locator("#nc-content-email .nc-problems").innerText().contains("patient information"));

        // and the rule cannot be switched on with them
        next(page);
        tick(d, "nc-rule-enable");
        button(d, "Save and switch on").click();
        d.locator("#nc-review .nc-problems").waitFor();
        assertEquals(0, jdbc.queryForObject("select count(*) from notification_rule where name = 'Careful rule'", Integer.class), "nothing was saved");
    }

    @Test
    void aRuleKeepsBothChannelsContentWhenItIsReopenedAndWhenItIsCopied() {
        aTemplate("EMAIL", "Study email", "New imaging study received", "A new imaging study has arrived.");
        aTemplate("IN_APP", "Study notice", "Study received", "A new study is awaiting intake review.");
        Long email = jdbc.queryForObject("select id from notification_template where name = 'Study email'", Long.class);
        Long inApp = jdbc.queryForObject("select id from notification_template where name = 'Study notice'", Long.class);

        jdbc.update("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, deliver_email, template_id, in_app_template_id, in_app_message_override, "
                + "created_at, updated_at, version) values ('Seeded rule', 'CASE_COMPLETED', false, true, true, ?, ?, 'Rule-specific message.', now(), now(), 0)", email, inApp);
        Long rule = jdbc.queryForObject("select id from notification_rule where name = 'Seeded rule'", Long.class);
        jdbc.update("insert into notification_recipient_ref (owner_type, owner_id, kind, ref_value) values ('RULE', ?, 'ROLE', 'USER')", rule);

        Page page = center("e2e-admin");

        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Edit Seeded rule")).click();
        Locator d = dialog(page);
        for (int i = 0; i < 4; i++) {
            next(page);
        }

        d.locator("#nc-content-note").waitFor();
        assertEquals("Study email", d.locator("#nc-rule-template input").inputValue());
        assertEquals("Study notice", d.locator("#nc-rule-inapp-template input").inputValue());
        assertTrue(d.locator("#nc-rule-inapp-own input").isChecked(), "the rule's own message is shown as the rule's own words");
        assertEquals("Rule-specific message.", d.locator("#nc-rule-inapp-message textarea").first().inputValue());
        assertEquals("Study received", d.locator("#nc-inapp-preview-bell .inapp-preview__title").innerText().trim(), "the title still comes from the template");
        assertTrue(d.locator("#nc-inapp-preview-bell").innerText().contains("Rule-specific message."));
        button(d, "Cancel").click();

        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Duplicate Seeded rule")).click();
        toast(page, "A copy was created. It is off until you switch it on.");

        var copy = jdbc.queryForMap("select template_id, in_app_template_id, in_app_message_override, enabled from notification_rule where name = 'Copy of Seeded rule'");

        assertEquals(email, ((Number) copy.get("template_id")).longValue());
        assertEquals(inApp, ((Number) copy.get("in_app_template_id")).longValue());
        assertEquals("Rule-specific message.", copy.get("in_app_message_override"));
        assertEquals(false, copy.get("enabled"));
    }

    // ------------------------------------------------------------ in-app templates

    @Test
    void anInAppTemplateHasItsOwnLimitsAndAPreviewShapedLikeTheBellAndThePage() {
        Page page = center("e2e-admin");
        page.locator("#nc-tab-templates").click();
        page.locator("#nc-template-create-inapp").click();

        Locator d = dialog(page);
        assertTrue(d.innerText().contains("New in-app template"));
        assertEquals("100", d.locator("#nc-template-subject input").getAttribute("maxlength"), "a notification title is short");
        assertEquals("300", d.locator("#nc-template-body textarea").first().getAttribute("maxlength"), "and so is its message");
        assertEquals(0, d.locator("#nc-template-test-send").count(), "there is no test email for a notification");

        d.locator("#nc-template-name input").fill("Study received (test)");
        d.locator("#nc-template-subject input").fill("Study received at {{site}}");
        d.locator("#nc-template-body textarea").first().fill("A new study is awaiting intake review.");

        d.locator("#nc-inapp-preview-bell").filter(new Locator.FilterOptions().setHasText("Study received at Example Imaging Center")).waitFor();
        assertTrue(d.locator("#nc-inapp-preview-page").innerText().contains("A new study is awaiting intake review."));
        assertTrue(d.locator("#nc-inapp-preview-page .severity-badge").isVisible());

        // a patient placeholder is refused, not previewed
        d.locator("#nc-template-subject input").fill("For {{patientName}}");
        d.locator(".nc-problems").waitFor();
        assertTrue(d.locator(".nc-problems").innerText().contains("patient information"));
        assertFalse(d.locator("#nc-inapp-preview-bell").innerText().contains("Sample Patient"));

        d.locator("#nc-template-subject input").fill("Study received at {{site}}");
        button(d, "Save template").click();
        toast(page, "Template saved.");

        assertEquals("IN_APP", jdbc.queryForObject("select channel from notification_template where name = 'Study received (test)'", String.class));

        // the list tells the two kinds apart and filters by channel
        page.locator("#nc-template-grid").getByText("Study received (test)").first().waitFor();
        assertTrue(page.locator("#nc-template-grid").innerText().contains("In-app"));
        page.locator("#nc-template-channel").click();
        page.locator("vaadin-select-item").filter(new Locator.FilterOptions().setHasText("Email")).first().click();
        page.waitForCondition(() -> !page.locator("#nc-template-grid").innerText().contains("Study received (test)"));
    }

    @Test
    void aCopyOfAnInAppTemplateIsAnInAppTemplateAndIsSwitchedOff() {
        aTemplate("IN_APP", "Original notice", "Study received", "A new study is awaiting intake review.");

        Page page = center("e2e-admin");
        page.locator("#nc-tab-templates").click();
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Duplicate Original notice")).click();
        toast(page, "A copy was created.");

        var copy = jdbc.queryForMap("select channel, active, subject from notification_template where name = 'Copy of Original notice'");

        assertEquals("IN_APP", copy.get("channel"));
        assertEquals(false, copy.get("active"));
        assertEquals("Study received", copy.get("subject"));
    }

    // ------------------------------------------------------------ the words reach the notification

    @Test
    void theNotificationCarriesTheRulesWordsAndTheBellShowsThemWhileTheEmailSaysSomethingElse() {
        loginAs("e2e-user"); // so that the person exists in the directory
        aTemplate("EMAIL", "Study email", "New imaging study received", "A new imaging study has arrived and is awaiting review.");
        aTemplate("IN_APP", "Study notice", "Study received", "A new study is awaiting intake review.");
        Long email = jdbc.queryForObject("select id from notification_template where name = 'Study email'", Long.class);
        Long inApp = jdbc.queryForObject("select id from notification_template where name = 'Study notice'", Long.class);

        jdbc.update("insert into notification_rule (name, trigger_code, enabled, deliver_in_app, deliver_email, template_id, in_app_template_id, created_at, updated_at, version) "
                + "values ('Live rule', 'CASE_COMPLETED', true, true, true, ?, ?, now(), now(), 0)", email, inApp);
        Long rule = jdbc.queryForObject("select id from notification_rule where name = 'Live rule'", Long.class);
        jdbc.update("insert into notification_recipient_ref (owner_type, owner_id, kind, ref_value) values ('RULE', ?, 'USER', ?)", rule, E2eSecurityConfiguration.subjectOf("e2e-user"));
        jdbc.update("update app_user_directory set email = 'e2e.user@example.test' where subject = ?", E2eSecurityConfiguration.subjectOf("e2e-user"));

        publisher.publish(NotificationRequest.of(NotificationCategory.CASE_COMPLETED, "cc-live-1").withText("A case was completed", "Open the dashboard.")
                .withCase(null, "North Clinic", null)).orElseThrow();

        assertEquals("Study received", jdbc.queryForObject("select title from notification where dedupe_key = 'cc-live-1'", String.class));
        assertEquals("New imaging study received", jdbc.queryForObject("select subject from email_outbox", String.class));

        Page page = loginAs("e2e-user");
        page.navigate(url("/"));
        page.locator("#notification-bell-button").click();
        page.locator(".notification-bell-row").filter(new Locator.FilterOptions().setHasText("Study received")).first().waitFor();
        assertTrue(page.locator(".notification-bell-row").first().innerText().contains("Study received"));
    }

    // ------------------------------------------------------------ themes and small screens

    @Test
    void thePreviewsFollowTheDarkThemeAndTheStepFitsASmallScreen() {
        Page page = center("e2e-admin");
        page.evaluate("t => localStorage.setItem('prism-theme', t)", "dark");
        page.navigate(url("/manage/alerts"));
        page.locator("#nc-tab-rules").waitFor();
        page.waitForCondition(() -> "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));

        toContentStep(page, "Dark rule");
        Locator d = dialog(page);
        tick(d, "nc-rule-inapp-own");
        d.locator("#nc-rule-inapp-title input").fill("Study received");
        d.locator("#nc-rule-inapp-message textarea").first().fill("A new study is awaiting intake review.");
        d.locator("#nc-inapp-preview-bell").waitFor();

        double luminance = ((Number) d.locator("#nc-inapp-preview-bell").evaluate("""
                el => { const m = getComputedStyle(el).backgroundColor.match(/\\d+(\\.\\d+)?/g).map(Number);
                        const f = c => { c /= 255; return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); };
                        return 0.2126 * f(m[0]) + 0.7152 * f(m[1]) + 0.0722 * f(m[2]); }""")).doubleValue();

        assertTrue(luminance < 0.25, "the preview sits on the dark card surface: " + luminance);

        page.setViewportSize(390, 800);
        page.waitForTimeout(300);
        assertTrue((Boolean) page.evaluate("document.documentElement.scrollWidth <= window.innerWidth + 2"), "the page does not scroll sideways");
        var next = d.locator("#nc-next").boundingBox();
        assertTrue(next != null && next.x >= 0 && next.x + next.width <= 392, "the Next button is inside the small screen: " + next);
        var preview = d.locator("#nc-inapp-preview-bell").boundingBox();
        assertTrue(preview != null && preview.x + preview.width <= 392, "and so is the preview: " + preview);
    }
}
