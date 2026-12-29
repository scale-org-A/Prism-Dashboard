package com.bms.processing.model;

/** What a patient order asks Prism to produce. */
public enum OrderType {
    /** A physical CD of the patient's data, shipped by Prism; the carrier and tracking number are recorded. */
    CD("CD"),
    /** Downloadable data: raw and processed ZIP files in secure storage, which BMS then shares through secure share. */
    LINKS("Download links");

    private final String label;

    OrderType(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }
}
