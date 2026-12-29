package com.bms.processing.navigation;

/** The tabs of the patient dialog that a link can ask for. {@link #DEFAULT} lets the dialog pick the section for the case's stage. */
public enum PatientTab {
    DEFAULT,
    OVERVIEW,
    THIRD_PARTY,
    ISSUES,
    FILES,
    ORDERS
}
