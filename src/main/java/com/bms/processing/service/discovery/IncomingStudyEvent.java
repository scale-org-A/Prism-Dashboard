package com.bms.processing.service.discovery;

/**
 * Published (inside the transaction that changed the study) when something about an incoming study needs a person's
 * attention. The notification module listens to this; discovery itself knows nothing about notifications.
 * The event carries ids only, never patient data.
 */
public record IncomingStudyEvent(Long studyId, Long endpointId, Kind kind) {

    public enum Kind {
        /** Conflicting identifiers, several candidate cases, or a possible duplicate: staff must decide. */
        NEEDS_REVIEW,
        /** No case fits. */
        UNMATCHED,
        /** Name, birth date or sex disagrees with the suggested case. */
        DEMOGRAPHIC_MISMATCH,
        /** The transfer never settled or is below the expected number of images. */
        INCOMPLETE_TRANSFER,
        /** A single case fits and the study looks settled: ready for staff to confirm. */
        READY_TO_CONFIRM
    }
}
