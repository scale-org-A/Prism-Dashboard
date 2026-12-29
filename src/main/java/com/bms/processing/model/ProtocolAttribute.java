package com.bms.processing.model;

/** Which series attribute a protocol requirement looks at. */
public enum ProtocolAttribute {
    SERIES_DESCRIPTION("Series description", false),
    PROTOCOL_NAME("Protocol name", false),
    SEQUENCE_NAME("Sequence name", true),
    MODALITY("Modality", true),
    MANUFACTURER("Manufacturer", true);

    private final String label;
    private final boolean header;

    ProtocolAttribute(String label, boolean header) {
        this.label = label;
        this.header = header;
    }

    public String label() {
        return label;
    }

    /**
     * True for attributes that come from the acquisition itself (sequence, modality, manufacturer) and not from a name a
     * technologist typed. A match on a free-text name is weaker evidence, and the result says so.
     */
    public boolean isHeaderAttribute() {
        return header;
    }
}
