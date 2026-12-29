package com.bms.processing.service.discovery;

import java.time.LocalDate;

/**
 * What an archive reported about one study, independent of how it was asked (QIDO-RS or C-FIND). Counts are
 * {@code null} when the archive did not report them; that is different from zero and drives the completeness label.
 */
public record DiscoveredStudyData(
        String studyInstanceUid,
        String patientId,
        String issuerOfPatientId,
        String patientName,
        LocalDate patientBirthDate,
        String patientSex,
        String accessionNumber,
        LocalDate studyDate,
        String studyTime,
        String studyDescription,
        String modalities,
        Integer seriesCount,
        Integer instanceCount
) {
}
