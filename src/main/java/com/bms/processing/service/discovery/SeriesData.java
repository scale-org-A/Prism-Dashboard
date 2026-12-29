package com.bms.processing.service.discovery;

import com.bms.processing.model.ProtocolAttribute;

/**
 * What an archive reported about one series, independent of how it was asked (QIDO-RS or C-FIND). A null attribute means
 * the archive did not report it, which is different from an empty value and is never read as "does not match".
 */
public record SeriesData(
        String seriesInstanceUid,
        Integer seriesNumber,
        String modality,
        String seriesDescription,
        String protocolName,
        String sequenceName,
        String manufacturer,
        Integer instanceCount
) {

    public String value(ProtocolAttribute attribute) {
        return switch (attribute) {
            case SERIES_DESCRIPTION -> seriesDescription;
            case PROTOCOL_NAME -> protocolName;
            case SEQUENCE_NAME -> sequenceName;
            case MODALITY -> modality;
            case MANUFACTURER -> manufacturer;
        };
    }

    /** A short label for messages: the number and description, never an identifier of a person. */
    public String label() {
        String description = seriesDescription == null || seriesDescription.isBlank() ? "(no description)" : seriesDescription;

        return seriesNumber == null ? description : "#" + seriesNumber + " " + description;
    }
}
