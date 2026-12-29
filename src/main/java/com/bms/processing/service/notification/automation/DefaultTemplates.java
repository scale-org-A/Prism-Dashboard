package com.bms.processing.service.notification.automation;

import java.util.List;

/**
 * The email templates a new installation starts with. They are written to contain no patient information and a link to sign in,
 * which is the safe way to tell someone that something needs a look. Seeded once (see {@link AutomationDefaults}); after that
 * they are ordinary templates that administrators may edit, duplicate or remove.
 */
public final class DefaultTemplates {

    /** Used only if the template a rule names has been removed or switched off while an email is being built. */
    public static final String FALLBACK_SUBJECT = "Prism: {{event}}";
    public static final String FALLBACK_BODY = """
            {{event}}

            Sign in to Prism to see the details: {{link}}

            This message contains no patient information.""";

    public record Seed(String name, String description, String subject, String body) {
    }

    /**
     * 10202026 The in-app starters: a short title and a short message each, written like the email ones to hold nothing about a patient.
     * They are examples to copy from and use as they are; a rule that names none keeps the text its event carries.
     */
    public static List<Seed> inAppSeeds() {
        return List.of(
                new Seed("Short notice (no patient information)",
                        "A one-line title and a one-sentence message. Safe for any event.",
                        "{{event}}",
                        "Something needs a look. Open this notification to see what."),
                new Seed("Study received",
                        "For a new imaging study that has arrived and is waiting for review.",
                        "Study received",
                        "A new study is awaiting intake review."),
                new Seed("Order notice (short)",
                        "For a CD or download-links order.",
                        "{{event}}",
                        "Type: {{orderType}}. Site: {{site}}. Due: {{deadline}}."),
                new Seed("Deadline notice (short)",
                        "For a case close to, or past, its processing deadline.",
                        "{{event}}",
                        "Site: {{site}}. Processing deadline: {{deadline}}."));
    }

    private DefaultTemplates() {
    }

    public static List<Seed> seeds() {
        return List.of(
                new Seed("Generic alert (no patient information)",
                        "A short notice that something needs a look, with a link to sign in. Safe to send to anyone.",
                        "Prism: {{event}}",
                        """
                                {{event}}

                                Site: {{site}}
                                Case status: {{caseStatus}}

                                Sign in to Prism to see the details: {{link}}

                                This message contains no patient information."""),
                new Seed("Processing deadline notice",
                        "For a case close to, or past, its processing deadline.",
                        "Prism: {{event}}",
                        """
                                {{event}}

                                Site: {{site}}
                                Processing deadline: {{deadline}}
                                Assigned operator: {{operator}}

                                Sign in to Prism to see the case: {{link}}

                                This message contains no patient information."""),
                new Seed("Order notice",
                        "For a CD or download-links order.",
                        "Prism: {{event}} ({{orderType}})",
                        """
                                {{event}}

                                Order type: {{orderType}}
                                Site: {{site}}
                                Due: {{deadline}}

                                Sign in to Prism to open the order: {{link}}

                                This message contains no patient information."""),
                new Seed("Issue or failure notice",
                        "For a blocking issue or a vendor failure.",
                        "Prism: {{event}}",
                        """
                                {{event}}

                                Site: {{site}}
                                Case status: {{caseStatus}}
                                Issue type: {{issueType}}
                                Vendor: {{vendor}}

                                Sign in to Prism to see what needs attention: {{link}}

                                This message contains no patient information.""")
        );
    }
}
