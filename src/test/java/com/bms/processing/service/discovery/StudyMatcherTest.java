package com.bms.processing.service.discovery;

import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.service.discovery.StudyMatcher.CaseCandidate;
import com.bms.processing.service.discovery.StudyMatcher.MatchResult;
import com.bms.processing.service.discovery.StudyMatcher.StudyFacts;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudyMatcherTest {

    private static final MatchingRules RULES = MatchingRules.defaults();
    private static final LocalDate SCAN = LocalDate.of(2026, 9, 28);
    private static final LocalDate DOB = LocalDate.of(1980, 1, 1);

    private static StudyFacts study(String patientId, String name, LocalDate dob, String accession) {
        return new StudyFacts("1.2.826.0.1.3680043.9.7133.1", patientId, null, name, dob, "F", accession, SCAN, "Test Site");
    }

    private static CaseCandidate caseOf(long id, String patientId, String last, String first, LocalDate dob) {
        return new CaseCandidate(id, patientId, last, first, dob, "F", null, null, SCAN, "Test Site", PatientStatus.UPCOMING);
    }

    private static boolean evidenceContains(MatchResult result, String text) {
        return result.evidence().stream().anyMatch(line -> line.contains(text));
    }

    // ------------------------------------------------------------ clear matches

    @Test
    void aStudyAlreadyLinkedToACaseIsMatchedWithFullConfidence() {
        CaseCandidate linked = new CaseCandidate(7L, "TEST-1", "Testpatient", "Synthetic", DOB, "F", null,
                "1.2.826.0.1.3680043.9.7133.1", SCAN, "Test Site", PatientStatus.ACQUIRED);

        MatchResult result = StudyMatcher.match(study("TEST-1", "TESTPATIENT^SYNTHETIC", DOB, null), List.of(linked), RULES);

        assertEquals(StudyReviewStatus.MATCHED, result.status());
        assertEquals(7L, result.caseId());
        assertEquals(100, result.confidence());
        assertTrue(evidenceContains(result, "STUDY_UID"));
    }

    @Test
    void patientIdPlusCorroboratingDemographicsIsMatchedButStillOnlyASuggestion() {
        MatchResult result = StudyMatcher.match(
                study("TEST-1", "TESTPATIENT^SYNTHETIC", DOB, null),
                List.of(caseOf(1, "TEST-1", "Testpatient", "Synthetic", DOB)), RULES);

        assertEquals(StudyReviewStatus.MATCHED, result.status());
        assertEquals(1L, result.caseId());
        assertTrue(result.confidence() >= RULES.autoThreshold());
        assertFalse(result.identifierConflict());
        assertFalse(result.demographicMismatch());
    }

    @Test
    void aLonePatientIdIsASuggestionThatNeedsReview() {
        MatchResult result = StudyMatcher.match(
                study("TEST-1", null, null, null),
                List.of(new CaseCandidate(1L, "TEST-1", "Other", "Person", null, null, null, null, null, null, PatientStatus.UPCOMING)),
                RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertEquals(1L, result.caseId());
        assertTrue(evidenceContains(result, "LOW_CONFIDENCE"));
    }

    @Test
    void noCaseAtAllIsUnmatched() {
        MatchResult result = StudyMatcher.match(
                study("NOBODY-9", "NOBODY^NONE", DOB, null),
                List.of(caseOf(1, "TEST-1", "Testpatient", "Synthetic", LocalDate.of(1990, 5, 5))), RULES);

        assertEquals(StudyReviewStatus.UNMATCHED, result.status());
        assertNull(result.caseId());
        assertEquals(0, result.confidence());
    }

    // ------------------------------------------------------------ conflicts are never resolved silently

    @Test
    void aDemographicMismatchOnAnLinkedStudyRequiresReview() {
        CaseCandidate linked = new CaseCandidate(7L, "TEST-1", "Testpatient", "Synthetic", DOB, "F", null,
                "1.2.826.0.1.3680043.9.7133.1", SCAN, "Test Site", PatientStatus.ACQUIRED);

        MatchResult result = StudyMatcher.match(
                study("TEST-1", "DIFFERENT^PERSON", LocalDate.of(1971, 3, 3), null), List.of(linked), RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(result.demographicMismatch());
        assertEquals(7L, result.caseId(), "the linked case is still offered, but a person must look");
    }

    @Test
    void aDifferentBirthDateBlocksAnAutomaticMatchEvenWithTheSamePatientId() {
        MatchResult result = StudyMatcher.match(
                study("TEST-1", "TESTPATIENT^SYNTHETIC", LocalDate.of(1999, 9, 9), null),
                List.of(caseOf(1, "TEST-1", "Testpatient", "Synthetic", DOB)), RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(result.demographicMismatch());
        assertTrue(evidenceContains(result, "BIRTH_DATE: differs"));
    }

    @Test
    void accessionAndPatientIdPointingAtDifferentCasesIsAnIdentifierConflict() {
        CaseCandidate byAccession = new CaseCandidate(1L, "OTHER-1", "Alpha", "A", DOB, "F", "ACC-100", null, SCAN, "Test Site", PatientStatus.UPCOMING);
        CaseCandidate byPatientId = new CaseCandidate(2L, "TEST-2", "Beta", "B", DOB, "F", null, null, SCAN, "Test Site", PatientStatus.UPCOMING);

        MatchResult result = StudyMatcher.match(
                study("TEST-2", "BETA^B", DOB, "ACC-100"), List.of(byAccession, byPatientId), RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(result.identifierConflict());
        assertFalse(result.otherCandidateIds().isEmpty(), "the other candidate is reported so staff can compare");
    }

    @Test
    void accessionMatchingWhilePatientIdDiffersOnTheSameCaseIsAConflict() {
        CaseCandidate onlyCandidate = new CaseCandidate(1L, "OTHER-1", "Alpha", "A", DOB, "F", "ACC-100", null, SCAN, "Test Site", PatientStatus.UPCOMING);

        MatchResult result = StudyMatcher.match(study("TEST-2", "ALPHA^A", DOB, "ACC-100"), List.of(onlyCandidate), RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(result.identifierConflict());
        assertTrue(evidenceContains(result, "accession matches but the patient ID differs"));
    }

    @Test
    void samePatientWithADifferentAccessionIsAConflictNotAMatch() {
        CaseCandidate candidate = new CaseCandidate(1L, "TEST-1", "Testpatient", "Synthetic", DOB, "F", "ACC-OLD", null, SCAN, "Test Site", PatientStatus.UPCOMING);

        MatchResult result = StudyMatcher.match(study("TEST-1", "TESTPATIENT^SYNTHETIC", DOB, "ACC-NEW"), List.of(candidate), RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(result.identifierConflict());
    }

    @Test
    void twoEquallyGoodCasesAreAmbiguousAndNeverPickedAutomatically() {
        MatchResult result = StudyMatcher.match(
                study("TEST-1", "TESTPATIENT^SYNTHETIC", DOB, null),
                List.of(caseOf(1, "TEST-1", "Testpatient", "Synthetic", DOB), caseOf(2, "TEST-1", "Testpatient", "Synthetic", DOB)),
                RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(evidenceContains(result, "AMBIGUOUS"));
        assertEquals(1, result.otherCandidateIds().size());
    }

    @Test
    void aCaseThatAlreadyHasADifferentStudyIsFlaggedAsAPossibleDuplicate() {
        CaseCandidate linkedElsewhere = new CaseCandidate(1L, "TEST-1", "Testpatient", "Synthetic", DOB, "F", null,
                "9.9.9.9", SCAN, "Test Site", PatientStatus.ACQUIRED);

        MatchResult result = StudyMatcher.match(study("TEST-1", "TESTPATIENT^SYNTHETIC", DOB, null), List.of(linkedElsewhere), RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(result.possibleDuplicate());
    }

    @Test
    void aCaseThatIsNotWaitingForImagesIsNotMatchedAutomatically() {
        CaseCandidate completed = new CaseCandidate(1L, "TEST-1", "Testpatient", "Synthetic", DOB, "F", null, null, SCAN,
                "Test Site", PatientStatus.COMPLETED);

        MatchResult result = StudyMatcher.match(study("TEST-1", "TESTPATIENT^SYNTHETIC", DOB, null), List.of(completed), RULES);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status());
        assertTrue(evidenceContains(result, "CASE_NOT_AWAITING_IMAGES"));
    }

    // ------------------------------------------------------------ name handling

    @Test
    void namesAreComparedWithoutCasePunctuationOrFullFirstNames() {
        assertEquals(StudyMatcher.compareNames("O'BRIEN^JOHN^MICHAEL", "O Brien", "John"), StudyMatcher.compareNames("OBRIEN^J", "O'Brien", "John"));
        assertEquals("MATCH", StudyMatcher.compareNames("SMITH^J", "Smith", "John").name());
        assertEquals("MATCH", StudyMatcher.compareNames("SMITH^JOHN MICHAEL", "Smith", "John").name());
        assertEquals("MATCH", StudyMatcher.compareNames("smith-jones^anna", "Smith Jones", "Anna").name());
        assertEquals("DIFFERENT", StudyMatcher.compareNames("SMITH^JANE", "Smith", "John").name());
        assertEquals("DIFFERENT", StudyMatcher.compareNames("JONES^JOHN", "Smith", "John").name());
        assertEquals("UNKNOWN", StudyMatcher.compareNames(null, "Smith", "John").name());
        assertEquals("UNKNOWN", StudyMatcher.compareNames("^^^", "Smith", "John").name());
    }

    // ------------------------------------------------------------ evidence, dates, rules

    @Test
    void evidenceNamesWhatAgreedButNeverContainsPatientValues() {
        MatchResult result = StudyMatcher.match(
                study("TEST-SECRET-77", "SECRETNAME^PERSON", DOB, "ACC-SECRET-5"),
                List.of(new CaseCandidate(1L, "TEST-SECRET-77", "Secretname", "Person", DOB, "F", "ACC-SECRET-5", null, SCAN, "Test Site", PatientStatus.UPCOMING)),
                RULES);

        String all = String.join("\n", result.evidence()).toUpperCase();
        assertFalse(all.contains("SECRET"), "evidence must not repeat identifiers or names: " + all);
        assertFalse(all.contains("1980"));
        assertTrue(evidenceContains(result, "PATIENT_ID: matches"));
        assertTrue(evidenceContains(result, "ACCESSION: matches"));
    }

    @Test
    void aStudyDateFarFromTheExpectedScanDateEarnsNoPoints() {
        StudyFacts farAway = new StudyFacts("1.2.3", "TEST-1", null, "TESTPATIENT^SYNTHETIC", DOB, "F", null,
                SCAN.plusDays(90), "Test Site");

        MatchResult result = StudyMatcher.match(farAway, List.of(caseOf(1, "TEST-1", "Testpatient", "Synthetic", DOB)), RULES);

        assertTrue(evidenceContains(result, "days from the expected scan date"));
        assertEquals(StudyReviewStatus.MATCHED, result.status(), "ID + name + birth date still reach the threshold");
        assertEquals(62, result.confidence());
    }

    @Test
    void anIssuerOnTheStudyIsReportedAsNotComparableBecauseCasesStoreNone() {
        StudyFacts withIssuer = new StudyFacts("1.2.3", "TEST-1", "HOSPITAL-A", "TESTPATIENT^SYNTHETIC", DOB, "F", null, SCAN, "Test Site");

        MatchResult result = StudyMatcher.match(withIssuer, List.of(caseOf(1, "TEST-1", "Testpatient", "Synthetic", DOB)), RULES);

        assertTrue(evidenceContains(result, "ISSUER"));
        assertFalse(String.join("", result.evidence()).contains("HOSPITAL-A"));
    }

    @Test
    void thresholdsAreConfigurable() {
        MatchingRules strict = new MatchingRules(40, 30, 10, 10, 2, 8, 0, 95, 30, 15, 14);

        MatchResult result = StudyMatcher.match(
                study("TEST-1", "TESTPATIENT^SYNTHETIC", DOB, null),
                List.of(caseOf(1, "TEST-1", "Testpatient", "Synthetic", DOB)), strict);

        assertEquals(StudyReviewStatus.REVIEW_REQUIRED, result.status(), "a stricter threshold sends the same evidence to review");
    }
}
