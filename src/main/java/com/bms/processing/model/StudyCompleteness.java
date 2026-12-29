package com.bms.processing.model;

/**
 * What is actually known about whether all of a study's images have arrived. A "stable" study has merely stopped
 * changing for a while; that is evidence, not proof, and the UI says so.
 */
public enum StudyCompleteness {
    /** The archive did not report instance counts, or nothing has been evaluated yet: completeness cannot be judged. */
    UNVERIFIED,
    /** Counts are being observed; they changed recently or the quiet period has not yet elapsed. */
    STABILIZING,
    /** Counts have not changed for the configured quiet period and number of polls. */
    STABLE,
    /** Evidence says images are missing or the transfer never settled. */
    INCOMPLETE,
    /** A staff member stated the study is complete (reason and person recorded). */
    ATTESTED;

    /** Stable enough for protocol validation and for a transition to Acquired without an explicit override. */
    public boolean isSettled() {
        return this == STABLE || this == ATTESTED;
    }
}
