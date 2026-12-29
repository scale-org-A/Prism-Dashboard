package com.bms.processing.model;

/**
 * Where an Upcoming item stands between "ordered" and "images received". The five states are what the Upcoming page
 * distinguishes; a study that merely exists in the archive is never treated as complete.
 */
public enum IntakeState {
    /** A case made by hand (or any case no study is attached to): nothing has been seen in the archive for it. */
    AWAITING_IMAGES("Manually created, awaiting images"),
    /** A study was found for the case (the poller matched it, or created the case from it) and staff have not finished verifying it. */
    AWAITING_VERIFICATION("Images discovered, awaiting verification"),
    /** A study no case reliably accounts for: several plausible cases, conflicting identifiers, or no usable case at all. */
    NEEDS_MATCHING("Needs matching"),
    /** The study is incomplete, or conflicts and duplicates were reported that staff have not resolved. */
    PROBLEM("Incomplete or problematic study"),
    /** Identity, association and image completeness are verified: Mark Received is allowed. */
    READY("Ready to mark received");

    private final String label;

    IntakeState(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
