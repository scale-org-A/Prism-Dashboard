package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import org.springframework.stereotype.Component;

/**
 * The initial rule set: nothing happens without a person, and a person may not skip the evidence quietly.
 * <ul>
 *   <li>Only Upcoming and Verifying cases can become Acquired.</li>
 *   <li>A dismissed study cannot be used.</li>
 *   <li>A study known to be incomplete is refused outright: attest it complete (with a reason) or wait for the images.</li>
 *   <li>A study that is not known to be settled (stabilizing or unverified) needs a written reason.</li>
 * </ul>
 */
@Component
public class StaffConfirmedTransitionPolicy implements AcquisitionTransitionPolicy {

    static final int MIN_REASON_LENGTH = 10;

    @Override
    public Decision evaluate(DiscoveredStudyEntity study, CaseRecordEntity record, String unsettledOverrideReason) {
        if (study.getReviewStatus() == StudyReviewStatus.DISMISSED) {
            return Decision.refuse("This study was dismissed. Reopen it first.");
        }

        PatientStatus status = record.getPatientStatus();

        if (status != PatientStatus.UPCOMING && status != PatientStatus.VERIFYING) {
            return Decision.refuse("Only Upcoming or Verifying cases can be marked acquired; this case is " + status + ".");
        }

        StudyCompleteness completeness = study.getCompleteness();

        if (completeness == StudyCompleteness.INCOMPLETE) {
            return Decision.refuse("This study is reported incomplete (" + nullToEmpty(study.getCompletenessBasis())
                    + "). Wait for the remaining images, or state that it is complete with a reason, before marking the case acquired.");
        }

        if (!completeness.isSettled()) {
            String reason = unsettledOverrideReason == null ? "" : unsettledOverrideReason.trim();

            if (reason.length() < MIN_REASON_LENGTH) {
                return Decision.refuse("The study is not known to be complete (" + completeness + "). "
                        + "Enter a reason of at least " + MIN_REASON_LENGTH + " characters to mark the case acquired anyway.");
            }
        }

        return Decision.allow();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }
}
