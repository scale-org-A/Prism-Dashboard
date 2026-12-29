package com.bms.processing.model;

/**
 * The outcome of comparing a study's series with a protocol rule. PASS means the required series were detected by the
 * rule's patterns; it does not say the acquisition parameters were right (see {@link ValidationEvidence}).
 */
public enum ValidationResult {
    PASS("Required series detected"),
    WARNING("Detected with warnings"),
    FAIL("Required series missing"),
    /** The data needed to decide is missing: no series metadata, or an attribute the archive does not report. */
    UNKNOWN("Cannot be determined");

    private final String label;

    ValidationResult(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** FAIL beats UNKNOWN beats WARNING beats PASS. */
    public static ValidationResult worst(ValidationResult a, ValidationResult b) {
        return rank(a) >= rank(b) ? a : b;
    }

    private static int rank(ValidationResult r) {
        return switch (r) {
            case PASS -> 0;
            case WARNING -> 1;
            case UNKNOWN -> 2;
            case FAIL -> 3;
        };
    }
}
