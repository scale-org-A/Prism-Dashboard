package com.bms.processing.model;

/** Lifecycle of one correction cycle on an already completed case. */
public enum CorrectionStatus {
    /** The case is reopened for correction; at most one cycle per case can be open. */
    OPEN,
    /** The correction was carried out and the case returned to a finalized state. */
    COMPLETED,
    /** The correction was abandoned and the case returned to COMPLETED. */
    CANCELLED
}
