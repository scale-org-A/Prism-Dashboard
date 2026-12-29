package com.bms.processing.service.discovery;

/**
 * A failed attempt to list studies. The message is safe to show and to store: it never contains URLs, credentials,
 * response bodies or identifiers. Only {@link #kind()} drives behaviour (fall back, back off, alert).
 */
public class DiscoveryException extends Exception {

    public enum Kind {
        /** DNS, refused connection, no route. */
        UNREACHABLE,
        TIMEOUT,
        /** 401/403 or a DICOM association rejection: credentials or AE title are wrong. */
        AUTH,
        /** The service does not offer this query (HTTP 404/405/501, or no C-FIND presentation context). */
        UNSUPPORTED,
        /** The archive answered with an error. */
        UNAVAILABLE,
        /** The answer could not be understood. */
        PROTOCOL,
        /** Not configured well enough to even try. */
        CONFIGURATION
    }

    private final Kind kind;

    public DiscoveryException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public DiscoveryException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }

    /** True when another method (C-FIND after QIDO) is worth trying. */
    public boolean allowsFallback() {
        return kind == Kind.UNREACHABLE || kind == Kind.UNSUPPORTED || kind == Kind.UNAVAILABLE
                || kind == Kind.TIMEOUT || kind == Kind.PROTOCOL;
    }
}
