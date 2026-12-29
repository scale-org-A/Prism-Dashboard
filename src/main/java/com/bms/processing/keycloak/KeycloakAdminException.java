package com.bms.processing.keycloak;

/**
 * A Keycloak Admin API call failed. The message is written for administrators and never contains
 * tokens, secrets, URLs, or response bodies, so it can be shown in the UI and logged.
 */
public class KeycloakAdminException extends RuntimeException {

    public enum Kind {
        NOT_CONFIGURED,
        UNREACHABLE,
        FORBIDDEN,
        NOT_FOUND,
        CONFLICT,
        INVALID,
        /** Keycloak accepted the request but could not send the email (no mail server, or it refused). */
        EMAIL_DELIVERY,
        /** Keycloak refused a password under the realm's password policy. */
        PASSWORD_POLICY,
        OTHER
    }

    private final Kind kind;

    public KeycloakAdminException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public KeycloakAdminException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind getKind() {
        return kind;
    }
}
