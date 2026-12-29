package com.bms.processing.service.intake;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 10202026 One report from the BMS_CACHE relay: "this object, of this series, of this study, arrived". Identifiers and counts only.
 * There is deliberately no field for a patient name, a patient ID, a birth date or any free text: whatever the sender adds beyond these
 * fields is ignored and never stored or logged, and the patient details of a study are looked up from the archive by Prism itself, once the
 * study has settled.
 *
 * @param eventId           the sender's own id for the report; a report repeated with the same id changes nothing
 * @param sourceAe          the AE title the objects were received from, when known (never used to filter anything out)
 * @param studyInstanceUid  the Study Instance UID (required)
 * @param seriesInstanceUid the Series Instance UID, when the report is about one series
 * @param instanceCount     how many objects this report covers (at least 1 when given)
 * @param eventAt           when the archive received them, as the sender saw it
 */
public record IntakeEvent(String eventId, String sourceAe, String studyInstanceUid, String seriesInstanceUid, Integer instanceCount, Instant eventAt) {

    /** A DICOM UID: digit groups separated by dots, at most 64 characters, no leading zero in a group (except a lone 0). */
    static final Pattern UID = Pattern.compile("^(0|[1-9][0-9]*)(\\.(0|[1-9][0-9]*))+$");

    /** An AE title is at most 16 characters of letters, digits and a few separators (never control characters). */
    static final Pattern AE = Pattern.compile("^[A-Za-z0-9._\\- ]{1,16}$");

    static final Pattern EVENT_ID = Pattern.compile("^[A-Za-z0-9._:\\-]{1,100}$");

    static final int MAX_INSTANCES = 1_000_000;

    /** Everything wrong with this report, in words for the sender. Empty means it is acceptable. */
    public List<String> problems(Instant now, java.time.Duration maxFuture) {
        List<String> problems = new ArrayList<>();

        if (eventId == null || !EVENT_ID.matcher(eventId).matches()) {
            problems.add("eventId is required: 1 to 100 letters, digits and . _ : -");
        }

        if (!validUid(studyInstanceUid)) {
            problems.add("studyInstanceUid is required and must be a DICOM UID (digits and dots, at most 64 characters)");
        }

        if (seriesInstanceUid != null && !validUid(seriesInstanceUid)) {
            problems.add("seriesInstanceUid must be a DICOM UID when given");
        }

        if (sourceAe != null && !AE.matcher(sourceAe).matches()) {
            problems.add("sourceAe must be 1 to 16 letters, digits or . _ - and spaces when given");
        }

        if (instanceCount != null && (instanceCount < 1 || instanceCount > MAX_INSTANCES)) {
            problems.add("instanceCount must be between 1 and " + MAX_INSTANCES + " when given");
        }

        if (eventAt == null) {
            problems.add("eventAt is required (an ISO-8601 instant)");
        } else if (eventAt.isAfter(now.plus(maxFuture))) {
            problems.add("eventAt is in the future");
        }

        return problems;
    }

    static boolean validUid(String uid) {
        return uid != null && uid.length() <= 64 && UID.matcher(uid).matches();
    }
}
