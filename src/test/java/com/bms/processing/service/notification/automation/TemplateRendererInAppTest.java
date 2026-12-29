package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.TemplateChannel;
import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 10202026 The in-app side of the placeholder registry and of the content a rule resolves: limits, refusals, truncation, preference order. */
class TemplateRendererInAppTest {

    @Test
    void aShortPlainTitleAndMessageAreValid() {
        assertTrue(TemplateRenderer.inAppProblems("Study received", true).isEmpty());
        assertTrue(TemplateRenderer.inAppProblems("A new study is awaiting intake review.\nSite: {{site}}", false).isEmpty());
    }

    @Test
    void emptyTextTooLongTextAndExtraLinesAreRefused() {
        assertEquals(1, TemplateRenderer.inAppProblems(" ", true).size());
        assertTrue(TemplateRenderer.inAppProblems("x".repeat(101), true).get(0).contains("100"));
        assertTrue(TemplateRenderer.inAppProblems("x".repeat(100), true).isEmpty(), "exactly the limit is allowed");
        assertTrue(TemplateRenderer.inAppProblems("x".repeat(301), false).get(0).contains("300"));
        assertTrue(TemplateRenderer.inAppProblems("a\nb", true).get(0).contains("single line"));
        assertTrue(TemplateRenderer.inAppProblems("1\n2\n3\n4\n5", false).get(0).contains("4 lines"));
        assertTrue(TemplateRenderer.inAppProblems("1\n2\n3\n4", false).isEmpty());
    }

    @Test
    void everyPatientPlaceholderAndTheEmailLinkAreRefusedWhateverTheInstallationAllowsInEmail() {
        for (TemplateVariable v : TemplateVariable.values()) {
            boolean refused = !TemplateRenderer.inAppProblems(v.placeholder(), false).isEmpty();

            assertEquals(!v.allowedInApp(), refused, v.placeholder());
        }

        assertTrue(TemplateRenderer.inAppProblems("{{patientName}}", false).get(0).contains("patient information"));
        assertFalse(TemplateVariable.PATIENT_ID.allowedInApp());
        assertFalse(TemplateVariable.LINK.allowedInApp());
        assertTrue(TemplateVariable.SITE.allowedInApp());
    }

    @Test
    void htmlUnknownAndUnfinishedPlaceholdersAreRefused() {
        assertTrue(TemplateRenderer.inAppProblems("<script>alert(1)</script>", false).stream().anyMatch(p -> p.contains("HTML")));
        assertTrue(TemplateRenderer.inAppProblems("{{nope}}", true).get(0).contains("not a known placeholder"));
        assertTrue(TemplateRenderer.inAppProblems("{{site", true).get(0).contains("unfinished"));
    }

    @Test
    void renderingFillsPlaceholdersOnceNeverEvaluatesAndCutsToTheLimit() {
        Map<TemplateVariable, String> values = new EnumMap<>(TemplateVariable.class);
        values.put(TemplateVariable.SITE, "North {{vendor}} Clinic");
        values.put(TemplateVariable.EVENT, "E".repeat(150));

        assertEquals("At North {{vendor}} Clinic", TemplateRenderer.renderInApp("At {{site}}", values, true), "a value is not scanned again");

        String cut = TemplateRenderer.renderInApp("{{event}}", values, true);

        assertEquals(100, cut.length());
        assertTrue(cut.endsWith("…"));
        assertEquals(300, TemplateRenderer.renderInApp("m".repeat(500), values, false).length());
    }

    // ------------------------------------------------------------ what a rule says on each channel

    private static NotificationTemplateEntity template(TemplateChannel channel, boolean active, String subject, String body) {
        NotificationTemplateEntity t = new NotificationTemplateEntity();
        t.setChannel(channel);
        t.setActive(active);
        t.setSubject(subject);
        t.setBody(body);

        return t;
    }

    @Test
    void theRulesOwnWordsBeatTheTemplateAndTheTemplateBeatsTheFallbackForEachPartAndChannelSeparately() {
        NotificationRuleEntity rule = new NotificationRuleEntity();
        NotificationTemplateEntity email = template(TemplateChannel.EMAIL, true, "Template subject", "Template body");
        NotificationTemplateEntity inApp = template(TemplateChannel.IN_APP, true, "Template title", "Template message");

        assertEquals("Template subject", RuleContent.email(rule, email).subject());
        assertEquals("Template title", RuleContent.inApp(rule, inApp).title());

        rule.setEmailSubjectOverride("Rule subject");
        rule.setInAppMessageOverride("Rule message");

        assertEquals("Rule subject", RuleContent.email(rule, email).subject());
        assertEquals("Template body", RuleContent.email(rule, email).body(), "only the part the rule wrote is replaced");
        assertEquals("Template title", RuleContent.inApp(rule, inApp).title());
        assertEquals("Rule message", RuleContent.inApp(rule, inApp).message());
    }

    @Test
    void aMissingSwitchedOffOrWrongChannelTemplateGivesTheSafeDefaults() {
        NotificationRuleEntity rule = new NotificationRuleEntity();

        assertEquals(DefaultTemplates.FALLBACK_SUBJECT, RuleContent.email(rule, null).subject());
        assertEquals(DefaultTemplates.FALLBACK_BODY, RuleContent.email(rule, template(TemplateChannel.EMAIL, false, "s", "b")).body());
        assertEquals(DefaultTemplates.FALLBACK_SUBJECT, RuleContent.email(rule, template(TemplateChannel.IN_APP, true, "s", "b")).subject());

        assertTrue(RuleContent.inApp(rule, null).isEmpty(), "no in-app words means: keep the event's own text");
        assertTrue(RuleContent.inApp(rule, template(TemplateChannel.IN_APP, false, "t", "m")).isEmpty());
        assertTrue(RuleContent.inApp(rule, template(TemplateChannel.EMAIL, true, "t", "m")).isEmpty());
        assertNull(RuleContent.inApp(rule, null).title());
    }

    @Test
    void blankOverridesCountAsNoOverride() {
        NotificationRuleEntity rule = new NotificationRuleEntity();
        rule.setEmailSubjectOverride("   ");
        rule.setInAppTitleOverride("");

        assertEquals(DefaultTemplates.FALLBACK_SUBJECT, RuleContent.email(rule, null).subject());
        assertTrue(RuleContent.inApp(rule, null).isEmpty());
    }
}
