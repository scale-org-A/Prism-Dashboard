package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;

import java.util.Optional;

/**
 * Builds an Upcoming case from what the archive reported about a study. Pure: nothing is saved here.
 *
 * The case is made from the study's own metadata only. It is NOT linked to the study (the study UID stays off the case until
 * staff verify and confirm the association), and it never carries anything the archive did not say.
 */
public final class StudyCaseFactory {

    private StudyCaseFactory() {
    }

    /**
     * Whether the study says enough to make a usable case: a patient surname and something that identifies the order or the
     * patient (an ID or an accession number). Without those a case would be a blank record for staff to fix, so staff match
     * the study by hand instead.
     */
    public static boolean hasEnoughMetadata(DiscoveredStudyEntity study) {
        return parse(study.getPatientName()).last() != null
                && (notBlank(study.getPatientId()) || notBlank(study.getAccessionNumber()));
    }

    public static Optional<CaseRecordEntity> from(DiscoveredStudyEntity study, DicomDiscoveryEndpointEntity endpoint) {
        if (!hasEnoughMetadata(study)) {
            return Optional.empty();
        }

        Name name = parse(study.getPatientName());
        CaseRecordEntity record = new CaseRecordEntity();

        record.setPatientLastName(name.last());
        record.setPatientFirstName(name.first());
        record.setPatientId(trimToNull(study.getPatientId()));
        record.setDateOfBirth(study.getPatientBirthDate());
        record.setSex(trimToNull(study.getPatientSex()));
        record.setAccessionNumber(trimToNull(study.getAccessionNumber()));
        record.setDateScanned(study.getStudyDate());
        record.setSiteName(endpoint == null ? null : trimToNull(endpoint.getSiteName()));
        record.setPatientStatus(PatientStatus.UPCOMING);

        // the same starting point CaseRecordService gives any new Upcoming case: nothing processed, nothing sent
        record.setImagesReceivedDate(null);
        record.setProcessedDate(null);
        record.setCompletedDate(null);
        record.setDuramapStatus(ThirdPartyStatus.NOT_SENT);
        record.setImekaStatus(ThirdPartyStatus.NOT_SENT);
        record.setNeuroreaderStatus(ThirdPartyStatus.NOT_SENT);

        return Optional.of(record);
    }

    record Name(String last, String first) {
    }

    /** DICOM person names are "Family^Given^Middle^Prefix^Suffix". Without a caret the whole value is the family name. */
    static Name parse(String dicomName) {
        if (dicomName == null || dicomName.isBlank()) {
            return new Name(null, null);
        }

        String[] parts = dicomName.split("\\^", -1);
        String last = trimToNull(parts[0]);
        String first = parts.length > 1 ? trimToNull(parts[1]) : null;

        return new Name(last, first);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String trimToNull(String value) {
        return notBlank(value) ? value.trim() : null;
    }
}
