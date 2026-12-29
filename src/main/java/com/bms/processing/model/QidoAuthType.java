package com.bms.processing.model;

/** How a DICOMweb (QIDO-RS) endpoint is authenticated. The credential itself is read from an environment variable. */
public enum QidoAuthType {
    NONE,
    /** The variable holds {@code user:password}. */
    BASIC,
    /** The variable holds an access token. */
    BEARER
}
