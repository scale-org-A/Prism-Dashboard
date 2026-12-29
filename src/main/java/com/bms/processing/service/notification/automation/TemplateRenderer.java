package com.bms.processing.service.notification.automation;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks and fills an email template. Pure.
 *
 * A template is plain text with {@code {{name}}} placeholders taken from {@link TemplateVariable}. Filling it is a text
 * replacement and nothing more: placeholders are never evaluated, replacement values are not scanned again (a value that happens
 * to contain "{{site}}" stays as typed), control characters are removed from values and a subject is a single line. HTML is
 * refused, because the message is sent as plain text and a tag would only confuse the reader.
 */
public final class TemplateRenderer {

    public static final int MAX_SUBJECT = 200;
    public static final int MAX_BODY = 5000;

    private static final Pattern PLACEHOLDER = Pattern.compile("\\{\\{\\s*([A-Za-z][A-Za-z0-9]*)\\s*}}");
    private static final Pattern HTML_TAG = Pattern.compile("</?[A-Za-z][^>]*>");
    private static final Pattern CONTROL = Pattern.compile("[\\p{Cntrl}&&[^\\n\\t]]");

    private TemplateRenderer() {
    }

    /** The registry variables a text uses (known placeholders only). */
    public static Set<TemplateVariable> used(String text) {
        Set<TemplateVariable> found = EnumSet.noneOf(TemplateVariable.class);

        if (text == null) {
            return found;
        }

        Matcher m = PLACEHOLDER.matcher(text);

        while (m.find()) {
            TemplateVariable.byCode(m.group(1)).ifPresent(found::add);
        }

        return found;
    }

    /**
     * Everything wrong with a subject or a body, in words an administrator can act on. Empty means it is valid.
     *
     * @param subject      true for the subject line
     * @param phiAllowed   whether patient placeholders are enabled on this installation
     */
    public static List<String> problems(String text, boolean subject, boolean phiAllowed) {
        List<String> problems = new ArrayList<>();
        String what = subject ? "The subject" : "The message";

        if (text == null || text.isBlank()) {
            problems.add(what + " cannot be empty.");

            return problems;
        }

        if (text.length() > (subject ? MAX_SUBJECT : MAX_BODY)) {
            problems.add(what + " is longer than " + (subject ? MAX_SUBJECT : MAX_BODY) + " characters.");
        }

        if (subject && (text.contains("\n") || text.contains("\r"))) {
            problems.add("The subject must be a single line.");
        }

        Set<String> unknown = new LinkedHashSet<>();
        Matcher m = PLACEHOLDER.matcher(text);

        while (m.find()) {
            TemplateVariable.byCode(m.group(1)).ifPresentOrElse(v -> {
                if (v.phi() && subject) {
                    problems.add("{{" + v.code() + "}} carries patient information and cannot be used in a subject.");
                } else if (v.phi() && !phiAllowed) {
                    problems.add("{{" + v.code() + "}} carries patient information, which this installation does not allow in email. "
                            + "Use the dashboard link instead.");
                }
            }, () -> unknown.add("{{" + m.group(1) + "}}"));
        }

        for (String u : unknown) {
            problems.add(u + " is not a known placeholder. Choose one from the list.");
        }

        String withoutPlaceholders = PLACEHOLDER.matcher(text).replaceAll("");

        if (withoutPlaceholders.contains("{{") || withoutPlaceholders.contains("}}")) {
            problems.add(what + " has an unfinished placeholder. A placeholder looks like {{site}}.");
        }

        if (HTML_TAG.matcher(text).find()) {
            problems.add(what + " contains HTML. Emails are sent as plain text, so write it without tags.");
        }

        return problems.stream().distinct().toList();
    }

    /** Fills the placeholders. A placeholder with no value becomes empty; an unknown one is left exactly as written. */
    public static String render(String text, Map<TemplateVariable, String> values, boolean subject) {
        if (text == null) {
            return "";
        }

        Matcher m = PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();

        while (m.find()) {
            String replacement = TemplateVariable.byCode(m.group(1))
                    .map(v -> clean(values.get(v), subject))
                    .orElse(m.group());

            m.appendReplacement(out, Matcher.quoteReplacement(replacement));
        }

        m.appendTail(out);

        return subject ? out.toString().replaceAll("\\s+", " ").trim() : out.toString().strip();
    }

    // ------------------------------------------------------------------ in-app notifications (10202026)

    /** A notification title is one short line; its message is a few short lines. Both are plain text. */
    public static final int MAX_IN_APP_TITLE = 100;
    public static final int MAX_IN_APP_MESSAGE = 300;
    public static final int MAX_IN_APP_LINES = 4;

    /**
     * Everything wrong with the title or the message of an in-app notification. The rules are the email rules, tightened: a shorter limit,
     * no patient placeholder whatever the installation allows (a notification is shown on shared screens and kept as history), no sign-in
     * link placeholder (the notification itself opens what it is about), and a title on one line.
     */
    public static List<String> inAppProblems(String text, boolean title) {
        List<String> problems = new ArrayList<>();
        String what = title ? "The title" : "The message";
        int max = title ? MAX_IN_APP_TITLE : MAX_IN_APP_MESSAGE;

        if (text == null || text.isBlank()) {
            problems.add(what + " cannot be empty.");

            return problems;
        }

        if (text.length() > max) {
            problems.add(what + " is longer than " + max + " characters.");
        }

        if (title && (text.contains("\n") || text.contains("\r"))) {
            problems.add("The title must be a single line.");
        }

        if (!title && text.lines().count() > MAX_IN_APP_LINES) {
            problems.add("The message can have at most " + MAX_IN_APP_LINES + " lines.");
        }

        Set<String> unknown = new LinkedHashSet<>();
        Matcher m = PLACEHOLDER.matcher(text);

        while (m.find()) {
            TemplateVariable.byCode(m.group(1)).ifPresentOrElse(v -> {
                if (v.phi()) {
                    problems.add("{{" + v.code() + "}} carries patient information, which a notification never shows. Open the patient to see it.");
                } else if (!v.allowedInApp()) {
                    problems.add("{{" + v.code() + "}} is for emails. A notification opens what it is about when it is clicked.");
                }
            }, () -> unknown.add("{{" + m.group(1) + "}}"));
        }

        for (String u : unknown) {
            problems.add(u + " is not a known placeholder. Choose one from the list.");
        }

        String withoutPlaceholders = PLACEHOLDER.matcher(text).replaceAll("");

        if (withoutPlaceholders.contains("{{") || withoutPlaceholders.contains("}}")) {
            problems.add(what + " has an unfinished placeholder. A placeholder looks like {{site}}.");
        }

        if (HTML_TAG.matcher(text).find()) {
            problems.add(what + " contains HTML. Notifications are plain text, so write it without tags.");
        }

        return problems.stream().distinct().toList();
    }

    /**
     * Fills an in-app title or message. Like {@link #render} (nothing is evaluated, values are not scanned again, control characters are
     * removed) and then cut to the limit, so a long value can never push a notification past what the screens are built for.
     */
    public static String renderInApp(String text, Map<TemplateVariable, String> values, boolean title) {
        String rendered = render(text, values, title);
        int max = title ? MAX_IN_APP_TITLE : MAX_IN_APP_MESSAGE;

        return rendered.length() <= max ? rendered : rendered.substring(0, max - 1).stripTrailing() + "…";
    }

    private static String clean(String value, boolean subject) {
        if (value == null) {
            return "";
        }

        String cleaned = CONTROL.matcher(value).replaceAll("");

        return subject ? cleaned.replaceAll("[\\r\\n\\t]+", " ").trim() : cleaned;
    }
}
