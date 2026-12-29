package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Lists the series of one study an archive holds. Read-only: implementations only ever query. Used after a study has
 * settled, for protocol validation.
 */
public interface SeriesMetadataClient {

    /** A DICOM UID: digits and dots. Anything else is refused before it can reach a URL or a query. */
    Pattern DICOM_UID = Pattern.compile("^[0-9]+(\\.[0-9]+)*$");

    /** Short label: "QIDO" or "CFIND". */
    String methodName();

    List<SeriesData> listSeries(DicomDiscoveryEndpointEntity endpoint, String studyInstanceUid) throws DiscoveryException;

    static void requireUid(String studyInstanceUid) throws DiscoveryException {
        if (studyInstanceUid == null || studyInstanceUid.length() > 64 || !DICOM_UID.matcher(studyInstanceUid).matches()) {
            throw new DiscoveryException(DiscoveryException.Kind.CONFIGURATION, "The study identifier is not a valid DICOM UID.");
        }
    }
}
