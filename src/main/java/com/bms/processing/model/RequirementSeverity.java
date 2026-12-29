package com.bms.processing.model;

/** Whether an unmet requirement fails the study or only raises a warning. */
public enum RequirementSeverity {
    /** Not meeting it fails the validation and, for a matched case, raises a blocking issue. */
    BLOCKING,
    /** Not meeting it only warns. */
    ADVISORY
}
