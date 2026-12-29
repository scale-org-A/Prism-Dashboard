package com.bms.processing.service.discovery;

import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.IntakeState;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;

import java.util.List;
import java.util.Optional;

/**
 * Pure rules for Upcoming: which state an item is in, and what staff must have verified before a case may be marked
 * received. No I/O and no clock, so every rule is tested on its own.
 *
 * Two kinds of item exist. A CASE may have studies attached (the poller matched one, created the case from one, or staff
 * linked one). A STUDY that no case accounts for has no case yet and is "needs matching".
 */
public final class IntakeStates {

    /** What staff state when they verify a study: who the patient is, which study it is, and that all images arrived. */
    public record Verification(boolean identity, boolean association, boolean completeness) {
        public static final Verification NONE = new Verification(false, false, false);

        public boolean all() {
            return identity && association && completeness;
        }
    }

    private IntakeStates() {
    }

    // ------------------------------------------------------------------ states

    /**
     * The state of a case given the studies that refer to it (dismissed studies are not counted by the caller). The order
     * of the rules matters: a problem outranks a missing verification, and nothing is READY until every attached study is.
     */
    public static IntakeState ofCase(List<DiscoveredStudyEntity> studiesOfCase) {
        List<DiscoveredStudyEntity> live = studiesOfCase == null ? List.of()
                : studiesOfCase.stream().filter(s -> s.getReviewStatus() != StudyReviewStatus.DISMISSED).toList();

        if (live.isEmpty()) {
            return IntakeState.AWAITING_IMAGES;
        }

        boolean allVerified = live.stream().allMatch(s -> s.getReviewStatus() == StudyReviewStatus.CONFIRMED && s.isFullyVerified());

        // images that changed or went missing after verification are a problem even for a verified study
        if (live.stream().anyMatch(s -> s.getCompleteness() == StudyCompleteness.INCOMPLETE)) {
            return IntakeState.PROBLEM;
        }

        if (allVerified) {
            return IntakeState.READY;
        }

        // conflicts, mismatches and duplicates that staff have not answered by confirming the study
        boolean unresolvedConcern = live.stream().anyMatch(s -> s.getReviewStatus() != StudyReviewStatus.CONFIRMED
                && (s.isIdentifierConflict() || s.isDemographicMismatch() || s.isPossibleDuplicate()
                        || s.getReviewStatus() == StudyReviewStatus.REVIEW_REQUIRED));

        return unresolvedConcern ? IntakeState.PROBLEM : IntakeState.AWAITING_VERIFICATION;
    }

    /** True for an open study that no case accounts for, so staff must match it (or create the case). */
    public static boolean needsMatching(DiscoveredStudyEntity study) {
        if (study.getReviewStatus().isClosed() || study.getMatchCaseId() != null || study.getCreatedCaseId() != null) {
            return false;
        }

        return study.getReviewStatus() == StudyReviewStatus.REVIEW_REQUIRED
                || study.getReviewStatus() == StudyReviewStatus.UNMATCHED
                || study.getReviewStatus() == StudyReviewStatus.DISCOVERED;
    }

    // ------------------------------------------------------------------ verification

    /**
     * Staff must state identity and association to link a study, and completeness too before a case is marked received.
     * Returns the reason a submission is refused, or empty when it is enough.
     */
    public static Optional<String> checkSubmitted(Verification submitted, boolean completenessRequired) {
        if (submitted == null || !submitted.identity()) {
            return Optional.of("Confirm that the patient in the study is the patient of this case (name, date of birth and ID).");
        }

        if (!submitted.association()) {
            return Optional.of("Confirm that this is the study ordered for this case (study date, description and accession).");
        }

        if (completenessRequired && !submitted.completeness()) {
            return Optional.of("Confirm that all images of the study have arrived.");
        }

        return Optional.empty();
    }

    /**
     * Whether a case may be marked received, given the studies that refer to it. A case no study refers to is unaffected:
     * there is nothing in the archive to verify. A case with a study needs that study confirmed and fully verified, and not
     * reported incomplete since. Returns the refusal, or empty when allowed.
     */
    public static Optional<String> refusalForMarkReceived(List<DiscoveredStudyEntity> studiesOfCase) {
        IntakeState state = ofCase(studiesOfCase);

        return switch (state) {
            case AWAITING_IMAGES, READY -> Optional.empty();
            case PROBLEM -> Optional.of("A study found for this case is incomplete or has unresolved conflicts. "
                    + "Open the study from Upcoming and resolve it before marking the images received.");
            default -> Optional.of("Images were found for this case. Verify the patient, the study and the completeness of the "
                    + "images (open the study from Upcoming) before marking them received.");
        };
    }
}
