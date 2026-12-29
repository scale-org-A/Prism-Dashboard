package com.bms.processing.service.notification.automation;

/**
 * Who a rule (or a recipient group) can address. Static kinds name a person or a set of people; dynamic kinds are resolved
 * when the notification is delivered, from the case itself, never when the rule is saved.
 */
public enum RecipientKind {
    USER("A person", "One Keycloak user.", false),
    ROLE("Everyone with a role", "Everyone who holds an application role (Admin, User, Viewer).", false),
    KEYCLOAK_GROUP("An organization group", "Everyone in a Keycloak group such as PRISM or BMS.", false),
    RESPONSIBLE_ORGANIZATION("The organization responsible for the case", "Prism or BMS, whichever owns the case when the event happens.", true),
    CASE_OPERATOR("The operator assigned to the case", "The person handling the case when the event happens, if someone is assigned.", true),
    SITE_CONTACTS("The site's contacts", "The email contacts recorded for the case's site (email only).", true),
    EXTERNAL_EMAIL("An outside email address", "Someone who does not sign in to Prism (email only, no patient information).", false),
    GROUP("A saved recipient group", "A reusable list built on the Recipients tab.", false);

    private final String label;
    private final String hint;
    private final boolean dynamic;

    RecipientKind(String label, String hint, boolean dynamic) {
        this.label = label;
        this.hint = hint;
        this.dynamic = dynamic;
    }

    public String label() {
        return label;
    }

    public String hint() {
        return hint;
    }

    /** Resolved from the case when the event happens. */
    public boolean isDynamic() {
        return dynamic;
    }

    /** Needs a value (a person, role, group, address or saved group). */
    public boolean needsValue() {
        return this == USER || this == ROLE || this == KEYCLOAK_GROUP || this == EXTERNAL_EMAIL || this == GROUP;
    }

    /** People who do not sign in to Prism: they can only be reached by email and only with a message free of patient data. */
    public boolean isExternal() {
        return this == EXTERNAL_EMAIL || this == SITE_CONTACTS;
    }
}
