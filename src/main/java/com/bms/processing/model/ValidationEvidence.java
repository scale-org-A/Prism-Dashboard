package com.bms.processing.model;

/**
 * How strong the basis of a validation result is. There is deliberately no level that means "protocol verified": this
 * system sees series metadata only, never pixel data or full acquisition parameters.
 */
public enum ValidationEvidence {
    /** No series metadata was available. */
    NONE("No series data"),
    /** The requirements that were met matched names typed by staff (series description, protocol name). */
    DESCRIPTION_ONLY("Detected from series or protocol names only"),
    /** At least one met requirement matched an acquisition attribute (sequence name, modality, manufacturer). */
    HEADER_ATTRIBUTES("Detected from acquisition attributes");

    private final String label;

    ValidationEvidence(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
