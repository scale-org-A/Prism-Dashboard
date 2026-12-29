package com.bms.processing.service.notification.automation;

import org.junit.jupiter.api.Test;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Template checking and filling: a registry of safe placeholders, plain text, no evaluation of anything, no patient data by default. */
class TemplateRendererTest {

    private static Map<TemplateVariable, String> values(Object... pairs) {
        Map<TemplateVariable, String> map = new EnumMap<>(TemplateVariable.class);

        for (int i = 0; i < pairs.length; i += 2) {
            map.put((TemplateVariable) pairs[i], (String) pairs[i + 1]);
        }

        return map;
    }

    // ------------------------------------------------------------ checking

    @Test
    void aTemplateOfKnownPlaceholdersAndPlainTextHasNoProblems() {
        assertTrue(TemplateRenderer.problems("Prism: {{event}}", true, false).isEmpty());
        assertTrue(TemplateRenderer.problems("{{event}} at {{ site }}\n\nOpen {{link}}", false, false).isEmpty(), "spaces inside the braces are fine");
    }

    @Test
    void anUnknownPlaceholderIsNamedAndRefused() {
        List<String> problems = TemplateRenderer.problems("Hello {{nonsense}} and {{site}}", false, false);

        assertEquals(1, problems.size());
        assertTrue(problems.get(0).contains("{{nonsense}}"), problems.toString());
    }

    @Test
    void nothingThatLooksLikeCodeIsAcceptedAsAPlaceholder() {
        for (String attempt : new String[] {"{{ 7*7 }}", "{{site.class}}", "{{T(java.lang.Runtime).getRuntime()}}", "{{site() }}", "{{#each x}}"}) {
            assertFalse(TemplateRenderer.problems(attempt, false, false).isEmpty(), attempt + " is refused");
        }

        // other syntaxes are not placeholders at all: they are ordinary text and stay exactly as written
        assertEquals("${site}", TemplateRenderer.render("${site}", values(TemplateVariable.SITE, "X"), false));
        assertEquals("#{site}", TemplateRenderer.render("#{site}", values(TemplateVariable.SITE, "X"), false));
        assertEquals("{X}", TemplateRenderer.render("{{{site}}}", values(TemplateVariable.SITE, "X"), false));
    }

    @Test
    void anUnfinishedPlaceholderIsRefused() {
        assertFalse(TemplateRenderer.problems("Site: {{site", false, false).isEmpty());
        assertFalse(TemplateRenderer.problems("Site: site}}", false, false).isEmpty());
        assertFalse(TemplateRenderer.problems("Site: {{ }}", false, false).isEmpty());
    }

    @Test
    void htmlIsRefusedBecauseTheEmailIsPlainText() {
        assertFalse(TemplateRenderer.problems("<b>Hello</b> {{site}}", false, false).isEmpty());
        assertFalse(TemplateRenderer.problems("<script>alert(1)</script>", false, false).isEmpty());
        assertTrue(TemplateRenderer.problems("5 < 7 and 9 > 3", false, false).isEmpty(), "a comparison is not a tag");
    }

    @Test
    void patientPlaceholdersAreRefusedInSubjectsAlwaysAndInBodiesUnlessTheInstallationAllowsThem() {
        assertFalse(TemplateRenderer.problems("Result for {{patientName}}", true, true).isEmpty(), "never in a subject, even when allowed");
        assertFalse(TemplateRenderer.problems("Patient {{patientId}}", false, false).isEmpty(), "off by default");
        assertTrue(TemplateRenderer.problems("Patient {{patientId}}", false, true).isEmpty(), "allowed in a body when the installation says so");
    }

    @Test
    void emptyTooLongAndMultiLineSubjectsAreRefused() {
        assertFalse(TemplateRenderer.problems("", true, false).isEmpty());
        assertFalse(TemplateRenderer.problems("   ", false, false).isEmpty());
        assertFalse(TemplateRenderer.problems("x".repeat(TemplateRenderer.MAX_SUBJECT + 1), true, false).isEmpty());
        assertFalse(TemplateRenderer.problems("x".repeat(TemplateRenderer.MAX_BODY + 1), false, false).isEmpty());
        assertFalse(TemplateRenderer.problems("line one\nline two", true, false).isEmpty());
    }

    @Test
    void usedListsOnlyTheKnownPlaceholders() {
        assertEquals(java.util.Set.of(TemplateVariable.SITE, TemplateVariable.LINK), TemplateRenderer.used("{{site}} {{link}} {{nope}} {{site}}"));
    }

    // ------------------------------------------------------------ filling

    @Test
    void placeholdersAreReplacedWithPlainTextAndMissingOnesBecomeEmpty() {
        String out = TemplateRenderer.render("Site {{site}} / operator [{{operator}}]", values(TemplateVariable.SITE, "North Clinic"), false);

        assertEquals("Site North Clinic / operator []", out);
    }

    @Test
    void aReplacementIsNeverScannedAgainSoAValueCannotSmuggleInAnotherPlaceholder() {
        String out = TemplateRenderer.render("{{site}}", values(TemplateVariable.SITE, "{{patientName}}", TemplateVariable.PATIENT_NAME, "Secret Name"), false);

        assertEquals("{{patientName}}", out);
        assertFalse(out.contains("Secret"));
    }

    @Test
    void valuesAreInsertedAsTextAndNeverExecutedOrReinterpreted() {
        String out = TemplateRenderer.render("{{site}}", values(TemplateVariable.SITE, "<img src=x onerror=alert(1)> $1 \\ ${x}"), false);

        assertEquals("<img src=x onerror=alert(1)> $1 \\ ${x}", out, "regex and replacement characters in a value are literal; the web page shows it as text");
    }

    @Test
    void aSubjectIsOneLineAndControlCharactersAreRemovedFromValues() {
        String subject = TemplateRenderer.render("Prism: {{site}}", values(TemplateVariable.SITE, "North\r\nBcc: attacker@example.test\u0000"), true);

        assertFalse(subject.contains("\n") || subject.contains("\r") || subject.contains("\u0000"), subject);
        assertEquals("Prism: North Bcc: attacker@example.test", subject);

        String body = TemplateRenderer.render("{{site}}", values(TemplateVariable.SITE, "a\u0007b\nc"), false);
        assertEquals("ab\nc", body, "control characters go, a line break in a body stays");
    }

    @Test
    void anUnknownPlaceholderInATextIsLeftAsWrittenWhenFilling() {
        assertEquals("{{nonsense}} here", TemplateRenderer.render("{{nonsense}} here", values(), false));
    }

    // ------------------------------------------------------------ the registry

    @Test
    void theRegistryNamesEveryPlaceholderOnceAndMarksExactlyThePatientOnesAsPhi() {
        java.util.Set<String> codes = new java.util.HashSet<>();

        for (TemplateVariable v : TemplateVariable.values()) {
            assertTrue(codes.add(v.code()), "duplicate code " + v.code());
            assertEquals("{{" + v.code() + "}}", v.placeholder());
            assertFalse(v.sample().isBlank());
        }

        assertEquals(java.util.Set.of(
                TemplateVariable.PATIENT_NAME,
                TemplateVariable.PATIENT_ID,
                TemplateVariable.PATIENT_FIRST_INITIAL,
    				TemplateVariable.PATIENT_LAST_NAME
			),
                java.util.Arrays.stream(TemplateVariable.values()).filter(TemplateVariable::phi).collect(java.util.stream.Collectors.toSet()));
    }

    @Test
    void placeholdersHaveValuesOnlyForTheEventsThatCarryThem() {
        assertTrue(TemplateVariable.ORDER_TYPE.availableFor(NotificationTrigger.ORDER_CREATED));
        assertFalse(TemplateVariable.ORDER_TYPE.availableFor(NotificationTrigger.CASE_COMPLETED));
        assertTrue(TemplateVariable.VENDOR.availableFor(NotificationTrigger.THIRD_PARTY_FAILURE));
        assertFalse(TemplateVariable.VENDOR.availableFor(NotificationTrigger.ORDER_OVERDUE));
        assertTrue(TemplateVariable.DEADLINE.availableFor(NotificationTrigger.SLA_EXCEEDED));
        assertFalse(TemplateVariable.DEADLINE.availableFor(NotificationTrigger.CASE_PROCESSED));
        assertTrue(TemplateVariable.ISSUE_TYPE.availableFor(NotificationTrigger.BLOCKING_ISSUE_CREATED));
        assertTrue(TemplateVariable.SITE.availableFor(NotificationTrigger.PATIENT_CREATED));
    }

    @Test
    void theStarterTemplatesPassTheirOwnChecksAndContainNoPatientPlaceholder() {
        for (DefaultTemplates.Seed seed : DefaultTemplates.seeds()) {
            assertTrue(TemplateRenderer.problems(seed.subject(), true, false).isEmpty(), seed.name());
            assertTrue(TemplateRenderer.problems(seed.body(), false, false).isEmpty(), seed.name());
            assertTrue(TemplateRenderer.used(seed.subject() + seed.body()).stream().noneMatch(TemplateVariable::phi), seed.name());
            assertTrue(seed.body().contains("{{link}}"), seed.name() + " points to the dashboard instead of carrying details");
        }

        assertTrue(TemplateRenderer.problems(DefaultTemplates.FALLBACK_SUBJECT, true, false).isEmpty());
        assertTrue(TemplateRenderer.problems(DefaultTemplates.FALLBACK_BODY, false, false).isEmpty());
    }
}
