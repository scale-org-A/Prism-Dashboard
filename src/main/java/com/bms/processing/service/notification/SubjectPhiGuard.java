package com.bms.processing.service.notification;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keeps patient data out of email subject lines, which travel through mail servers, appear on lock screens and are
 * logged by many systems. Applied to the subjects of the older template-based group emails, whose templates an
 * administrator can edit to contain {{patientName}} and similar placeholders.
 *
 * Placeholders for patient fields are removed, and the actual patient name and identifier (when known) are removed
 * wherever they still appear. The email BODY is not changed: bodies are sent only to the configured notification groups.
 */
public final class SubjectPhiGuard {

    private static final Pattern PATIENT_PLACEHOLDER = Pattern.compile("\\{\\{\\s*(patientName|patientId|firstName|lastName)\\s*\\}\\}", Pattern.CASE_INSENSITIVE);

    private SubjectPhiGuard() {
    }

    public static String sanitize(String subject, String... patientValues) {
        if (subject == null) {
            return "Prism notification";
        }

        String result = PATIENT_PLACEHOLDER.matcher(subject).replaceAll("");

        for (String value : patientValues) {
            if (value != null && value.trim().length() >= 2) {
                result = Pattern.compile(Pattern.quote(value.trim()), Pattern.CASE_INSENSITIVE)
                        .matcher(result).replaceAll(Matcher.quoteReplacement(""));
            }
        }

        // tidy what removal leaves behind: empty brackets, doubled spaces, dangling separators
        result = result.replaceAll("\\(\\s*\\)|\\[\\s*\\]", "").replaceAll("\\s{2,}", " ").replaceAll("\\s*[:\\-,]\\s*$", "").replaceAll("^\\s*[:\\-,]\\s*", "").trim();

        return result.isEmpty() ? "Prism notification" : result;
    }
}
