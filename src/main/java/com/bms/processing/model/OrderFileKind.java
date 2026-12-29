package com.bms.processing.model;

/** Which of the two ZIP files of a LINKS order a file is. */
public enum OrderFileKind {
    RAW("Raw data"),
    PROCESSED("Processed data");

    private final String label;

    OrderFileKind(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
