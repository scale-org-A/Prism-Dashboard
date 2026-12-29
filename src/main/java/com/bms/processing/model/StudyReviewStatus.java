package com.bms.processing.model;

/** Where a discovered study stands in the study work queue on the Upcoming page. */
public enum StudyReviewStatus {
    /** Just discovered; not yet matched. */
    DISCOVERED,
    /** Exactly one case fits with enough evidence and nothing conflicts. Still needs staff confirmation to link. */
    MATCHED,
    /** No case fits. */
    UNMATCHED,
    /** Identifiers or demographics conflict, several cases fit, or it may duplicate another study: staff must decide. */
    REVIEW_REQUIRED,
    /** Staff confirmed the association (and the case is linked to the study). */
    CONFIRMED,
    /** Staff decided this study needs no action (for example a phantom or a non-Prism exam). */
    DISMISSED;

    /** Closed states are not re-matched automatically. */
    public boolean isClosed() {
        return this == CONFIRMED || this == DISMISSED;
    }
}
