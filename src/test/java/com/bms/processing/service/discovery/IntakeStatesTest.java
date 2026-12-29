package com.bms.processing.service.discovery;

import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.IntakeState;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.service.discovery.IntakeStates.Verification;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The Upcoming states and the Mark Received gate, as pure rules. */
class IntakeStatesTest {

    private static DiscoveredStudyEntity study(StudyReviewStatus status, StudyCompleteness completeness) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setReviewStatus(status);
        s.setCompleteness(completeness);
        return s;
    }

    private static DiscoveredStudyEntity verified() {
        DiscoveredStudyEntity s = study(StudyReviewStatus.CONFIRMED, StudyCompleteness.STABLE);
        s.setIdentityVerified(true);
        s.setAssociationVerified(true);
        s.setCompletenessVerified(true);
        return s;
    }

    // ------------------------------------------------------------ the five states of a case

    @Test
    void aCaseNoStudyIsAttachedToIsAwaitingImages() {
        assertEquals(IntakeState.AWAITING_IMAGES, IntakeStates.ofCase(List.of()));
        assertEquals(IntakeState.AWAITING_IMAGES, IntakeStates.ofCase(null));
    }

    @Test
    void aDismissedStudyDoesNotCount() {
        assertEquals(IntakeState.AWAITING_IMAGES, IntakeStates.ofCase(List.of(study(StudyReviewStatus.DISMISSED, StudyCompleteness.STABLE))));
    }

    @Test
    void aMatchedStudyThatNobodyHasVerifiedIsAwaitingVerificationHoweverCompleteItLooks() {
        assertEquals(IntakeState.AWAITING_VERIFICATION, IntakeStates.ofCase(List.of(study(StudyReviewStatus.MATCHED, StudyCompleteness.STABLE))));
        assertEquals(IntakeState.AWAITING_VERIFICATION, IntakeStates.ofCase(List.of(study(StudyReviewStatus.MATCHED, StudyCompleteness.ATTESTED))),
                "existing in the archive, even settled, is not verification");
    }

    @Test
    void aStudyStillArrivingIsStillAwaitingVerificationNotReady() {
        assertEquals(IntakeState.AWAITING_VERIFICATION, IntakeStates.ofCase(List.of(study(StudyReviewStatus.MATCHED, StudyCompleteness.STABILIZING))));
        assertEquals(IntakeState.AWAITING_VERIFICATION, IntakeStates.ofCase(List.of(study(StudyReviewStatus.MATCHED, StudyCompleteness.UNVERIFIED))));
    }

    @Test
    void anIncompleteStudyIsAProblem() {
        assertEquals(IntakeState.PROBLEM, IntakeStates.ofCase(List.of(study(StudyReviewStatus.MATCHED, StudyCompleteness.INCOMPLETE))));
    }

    @Test
    void conflictsMismatchesAndDuplicatesAreProblemsUntilStaffConfirmTheStudy() {
        for (int i = 0; i < 3; i++) {
            DiscoveredStudyEntity s = study(StudyReviewStatus.REVIEW_REQUIRED, StudyCompleteness.STABLE);
            s.setMatchCaseId(5L);
            s.setIdentifierConflict(i == 0);
            s.setDemographicMismatch(i == 1);
            s.setPossibleDuplicate(i == 2);

            assertEquals(IntakeState.PROBLEM, IntakeStates.ofCase(List.of(s)), "concern " + i);
        }
    }

    @Test
    void aStudyThatNeedsReviewIsAProblemEvenWithoutAFlag() {
        DiscoveredStudyEntity s = study(StudyReviewStatus.REVIEW_REQUIRED, StudyCompleteness.STABLE);
        s.setMatchCaseId(5L);

        assertEquals(IntakeState.PROBLEM, IntakeStates.ofCase(List.of(s)));
    }

    @Test
    void aFullyVerifiedConfirmedStudyIsReadyEvenIfConflictsWereReportedBecauseStaffAnsweredThem() {
        DiscoveredStudyEntity s = verified();
        s.setPossibleDuplicate(true);
        s.setDemographicMismatch(true);

        assertEquals(IntakeState.READY, IntakeStates.ofCase(List.of(s)));
    }

    @Test
    void aConfirmedStudyMissingAnyOneVerificationIsNotReady() {
        for (int missing = 0; missing < 3; missing++) {
            DiscoveredStudyEntity s = verified();

            switch (missing) {
                case 0 -> s.setIdentityVerified(false);
                case 1 -> s.setAssociationVerified(false);
                default -> s.setCompletenessVerified(false);
            }

            assertEquals(IntakeState.AWAITING_VERIFICATION, IntakeStates.ofCase(List.of(s)), "missing #" + missing);
        }
    }

    @Test
    void verifiedImagesThatLaterTurnOutIncompleteAreAProblemAgain() {
        DiscoveredStudyEntity s = verified();
        s.setCompleteness(StudyCompleteness.INCOMPLETE);

        assertEquals(IntakeState.PROBLEM, IntakeStates.ofCase(List.of(s)));
    }

    @Test
    void withSeveralStudiesEveryOneMustBeVerifiedAndOneProblemSpoilsIt() {
        assertEquals(IntakeState.READY, IntakeStates.ofCase(List.of(verified(), verified())));
        assertEquals(IntakeState.AWAITING_VERIFICATION, IntakeStates.ofCase(List.of(verified(), study(StudyReviewStatus.MATCHED, StudyCompleteness.STABLE))));
        assertEquals(IntakeState.PROBLEM, IntakeStates.ofCase(List.of(verified(), study(StudyReviewStatus.MATCHED, StudyCompleteness.INCOMPLETE))));
    }

    // ------------------------------------------------------------ needs matching

    @Test
    void anOpenStudyNoCaseAccountsForNeedsMatching() {
        for (StudyReviewStatus status : List.of(StudyReviewStatus.REVIEW_REQUIRED, StudyReviewStatus.UNMATCHED, StudyReviewStatus.DISCOVERED)) {
            assertTrue(IntakeStates.needsMatching(study(status, StudyCompleteness.STABLE)), status.name());
        }
    }

    @Test
    void aStudyWithACaseOrACreatedCaseOrAClosedStatusDoesNotNeedMatching() {
        DiscoveredStudyEntity withCase = study(StudyReviewStatus.REVIEW_REQUIRED, StudyCompleteness.STABLE);
        withCase.setMatchCaseId(3L);
        DiscoveredStudyEntity created = study(StudyReviewStatus.UNMATCHED, StudyCompleteness.STABLE);
        created.setCreatedCaseId(9L);

        assertFalse(IntakeStates.needsMatching(withCase), "it is a problem on that case instead");
        assertFalse(IntakeStates.needsMatching(created));
        assertFalse(IntakeStates.needsMatching(study(StudyReviewStatus.CONFIRMED, StudyCompleteness.STABLE)));
        assertFalse(IntakeStates.needsMatching(study(StudyReviewStatus.DISMISSED, StudyCompleteness.STABLE)));
        assertFalse(IntakeStates.needsMatching(study(StudyReviewStatus.MATCHED, StudyCompleteness.STABLE)));
    }

    // ------------------------------------------------------------ what staff must state

    @Test
    void linkingNeedsIdentityAndAssociationAndMarkingReceivedNeedsCompletenessToo() {
        assertTrue(IntakeStates.checkSubmitted(new Verification(true, true, false), false).isEmpty());
        assertTrue(IntakeStates.checkSubmitted(new Verification(true, true, false), true).isPresent());
        assertTrue(IntakeStates.checkSubmitted(new Verification(true, true, true), true).isEmpty());
    }

    @Test
    void eachMissingConfirmationIsNamedInTheRefusal() {
        assertTrue(IntakeStates.checkSubmitted(new Verification(false, true, true), true).orElseThrow().contains("patient"));
        assertTrue(IntakeStates.checkSubmitted(new Verification(true, false, true), true).orElseThrow().contains("study ordered"));
        assertTrue(IntakeStates.checkSubmitted(new Verification(true, true, false), true).orElseThrow().contains("images"));
        assertTrue(IntakeStates.checkSubmitted(null, false).isPresent());
        assertTrue(IntakeStates.checkSubmitted(Verification.NONE, false).isPresent());
    }

    // ------------------------------------------------------------ the Mark Received gate

    @Test
    void aCaseWithNoStudyMayBeMarkedReceivedAsBefore() {
        assertTrue(IntakeStates.refusalForMarkReceived(List.of()).isEmpty());
    }

    @Test
    void aCaseWithAVerifiedStudyMayBeMarkedReceived() {
        assertTrue(IntakeStates.refusalForMarkReceived(List.of(verified())).isEmpty());
    }

    @Test
    void aCaseWithAnUnverifiedOrProblemStudyMayNot() {
        assertTrue(IntakeStates.refusalForMarkReceived(List.of(study(StudyReviewStatus.MATCHED, StudyCompleteness.STABLE))).orElseThrow()
                .contains("Verify"));
        assertTrue(IntakeStates.refusalForMarkReceived(List.of(study(StudyReviewStatus.MATCHED, StudyCompleteness.INCOMPLETE))).orElseThrow()
                .contains("incomplete"));
    }
}
