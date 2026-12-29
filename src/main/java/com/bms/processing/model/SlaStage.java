package com.bms.processing.model;

/**
 * The measured spans of the workflow. A policy sets a target for one of them.
 * UPCOMING = waiting for images; ACQUIRED = waiting for processing to start; PROCESSING = in processing (including
 * waiting for vendors); PROCESSED = waiting for final completion; TOTAL = from images received to completion;
 * THIRD_PARTY = one vendor from sent to a result.
 */
public enum SlaStage {
    UPCOMING,
    ACQUIRED,
    PROCESSING,
    PROCESSED,
    TOTAL,
    THIRD_PARTY
}
