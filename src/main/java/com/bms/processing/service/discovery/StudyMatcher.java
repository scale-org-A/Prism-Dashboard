package com.bms.processing.service.discovery;

import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyReviewStatus;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Compares one discovered study with candidate cases and reports a suggestion with its evidence.
 *
 * Pure and deliberately conservative. It never links anything: even a perfect match is only "MATCHED", and a person
 * confirms. Whenever identifiers conflict, several cases fit, the target case is not waiting for images, or
 * demographics disagree, the answer is REVIEW_REQUIRED with the reasons listed, never a silent association.
 * Evidence lines name what agreed or differed but never contain the patient's values.
 */
public final class StudyMatcher {

    private StudyMatcher() {
    }

    /** What the matcher needs to know about the study. */
    public record StudyFacts(
            String studyInstanceUid,
            String patientId,
            String issuerOfPatientId,
            String patientName,
            LocalDate birthDate,
            String sex,
            String accessionNumber,
            LocalDate studyDate,
            String siteName
    ) {
    }

    /** What the matcher needs to know about one case. */
    public record CaseCandidate(
            Long caseId,
            String patientId,
            String lastName,
            String firstName,
            LocalDate birthDate,
            String sex,
            String accessionNumber,
            String linkedStudyUid,
            LocalDate dateScanned,
            String siteName,
            PatientStatus status
    ) {
    }

    public record MatchResult(
            StudyReviewStatus status,
            Long caseId,
            int confidence,
            List<String> evidence,
            boolean identifierConflict,
            boolean demographicMismatch,
            boolean possibleDuplicate,
            List<Long> otherCandidateIds
    ) {
    }

    private record Scored(
            CaseCandidate candidate,
            int score,
            List<String> evidence,
            boolean uidLinked,
            boolean idMatch,
            boolean accessionMatch,
            boolean identifierConflict,
            boolean demographicMismatch,
            boolean linkedToAnotherStudy
    ) {
    }

    public static MatchResult match(StudyFacts study, List<CaseCandidate> candidates, MatchingRules rules) {
        List<Scored> scored = new ArrayList<>();

        for (CaseCandidate candidate : candidates) {
            Scored result = score(study, candidate, rules);

            if (result.uidLinked() || result.score() >= rules.reviewThreshold()) {
                scored.add(result);
            }
        }

        if (scored.isEmpty()) {
            return new MatchResult(StudyReviewStatus.UNMATCHED, null, 0,
                    List.of("NO_CANDIDATE: no case reaches the review threshold"), false, false, false, List.of());
        }

        scored.sort(Comparator.comparingInt((Scored s) -> s.uidLinked() ? 1 : 0).reversed()
                .thenComparing(Comparator.comparingInt(Scored::score).reversed()));

        Scored best = scored.get(0);
        Scored second = scored.size() > 1 ? scored.get(1) : null;

        List<String> evidence = new ArrayList<>(best.evidence());
        boolean identifierConflict = best.identifierConflict();
        boolean demographicMismatch = best.demographicMismatch();
        boolean possibleDuplicate = best.linkedToAnotherStudy();

        // Two cases each holding a different strong identifier of this study: the identifiers disagree with each other.
        if (second != null && !best.uidLinked() && crossIdentifierConflict(best, second)) {
            identifierConflict = true;
            evidence.add("IDENTIFIERS_POINT_TO_DIFFERENT_CASES: patient ID and accession match different cases");
        }

        if (best.linkedToAnotherStudy()) {
            evidence.add("CASE_ALREADY_LINKED_TO_ANOTHER_STUDY: this may be a second or duplicate study");
        }

        boolean ambiguous = second != null && !best.uidLinked() && best.score() - second.score() < rules.margin();

        if (ambiguous) {
            evidence.add("AMBIGUOUS: another case scores within " + rules.margin() + " points");
        }

        boolean awaitingImages = best.uidLinked()
                || best.candidate().status() == null
                || best.candidate().status() == PatientStatus.UPCOMING
                || best.candidate().status() == PatientStatus.VERIFYING;

        if (!awaitingImages) {
            evidence.add("CASE_NOT_AWAITING_IMAGES: the case is already " + best.candidate().status());
        }

        boolean strongEnough = best.uidLinked() || best.score() >= rules.autoThreshold();

        StudyReviewStatus status = strongEnough
                && !identifierConflict
                && !demographicMismatch
                && !possibleDuplicate
                && !ambiguous
                && awaitingImages
                ? StudyReviewStatus.MATCHED
                : StudyReviewStatus.REVIEW_REQUIRED;

        if (status == StudyReviewStatus.REVIEW_REQUIRED && !strongEnough) {
            evidence.add("LOW_CONFIDENCE: below the automatic threshold of " + rules.autoThreshold());
        }

        List<Long> others = scored.stream().skip(1).map(s -> s.candidate().caseId()).toList();

        return new MatchResult(status, best.candidate().caseId(), Math.min(100, best.uidLinked() ? 100 : best.score()),
                evidence, identifierConflict, demographicMismatch, possibleDuplicate, others);
    }

    // ------------------------------------------------------------------ scoring

    private static Scored score(StudyFacts study, CaseCandidate c, MatchingRules rules) {
        List<String> evidence = new ArrayList<>();
        int score = 0;
        boolean uidLinked = notBlank(study.studyInstanceUid()) && study.studyInstanceUid().equals(c.linkedStudyUid());
        boolean idMatch = false;
        boolean accessionMatch = false;
        boolean identifierConflict = false;
        boolean demographicMismatch = false;

        if (uidLinked) {
            evidence.add("STUDY_UID: this case is already linked to this study");
        }

        // patient identifier (and its issuer)
        if (notBlank(study.patientId()) && notBlank(c.patientId())) {
            if (normalizeId(study.patientId()).equals(normalizeId(c.patientId()))) {
                idMatch = true;
                score += rules.weightPatientId();
                evidence.add("PATIENT_ID: matches");

                if (notBlank(study.issuerOfPatientId())) {
                    // Cases store no issuer, so an ID that happens to coincide across issuers cannot be told apart here.
                    evidence.add("ISSUER: the archive states an issuer of the patient ID; Prism cases store none, so it was not compared");
                }
            } else {
                evidence.add("PATIENT_ID: differs");
            }
        } else {
            evidence.add("PATIENT_ID: not available on both sides");
        }

        // accession
        if (notBlank(study.accessionNumber()) && notBlank(c.accessionNumber())) {
            if (normalizeId(study.accessionNumber()).equals(normalizeId(c.accessionNumber()))) {
                accessionMatch = true;
                score += rules.weightAccession();
                evidence.add("ACCESSION: matches");
            } else {
                evidence.add("ACCESSION: differs");

                if (idMatch) {
                    // Same patient, but the case already carries a different order number.
                    identifierConflict = true;
                    evidence.add("IDENTIFIER_CONFLICT: same patient ID but a different accession number");
                }
            }
        }

        // an identifier that matches while the patient ID clearly differs is a conflict, not a partial match
        if (accessionMatch && notBlank(study.patientId()) && notBlank(c.patientId()) && !idMatch) {
            identifierConflict = true;
            evidence.add("IDENTIFIER_CONFLICT: accession matches but the patient ID differs");
        }

        // demographics: supporting evidence only, but a disagreement is always surfaced
        if (study.birthDate() != null && c.birthDate() != null) {
            if (study.birthDate().equals(c.birthDate())) {
                score += rules.weightBirthDate();
                evidence.add("BIRTH_DATE: matches");
            } else {
                demographicMismatch = true;
                evidence.add("BIRTH_DATE: differs");
            }
        }

        NameComparison names = compareNames(study.patientName(), c.lastName(), c.firstName());

        if (names == NameComparison.MATCH) {
            score += rules.weightName();
            evidence.add("NAME: matches");
        } else if (names == NameComparison.DIFFERENT) {
            demographicMismatch = true;
            evidence.add("NAME: differs");
        }

        if (notBlank(study.sex()) && notBlank(c.sex())) {
            if (sexCode(study.sex()).equals(sexCode(c.sex()))) {
                score += rules.weightSex();
                evidence.add("SEX: matches");
            } else {
                demographicMismatch = true;
                evidence.add("SEX: differs");
            }
        }

        // expected study date
        if (study.studyDate() != null && c.dateScanned() != null) {
            long days = Math.abs(ChronoUnit.DAYS.between(study.studyDate(), c.dateScanned()));

            if (days <= rules.dateWindowDays()) {
                score += rules.weightStudyDate();
                evidence.add("STUDY_DATE: within " + rules.dateWindowDays() + " days of the expected scan date");
            } else {
                evidence.add("STUDY_DATE: " + days + " days from the expected scan date");
            }
        }

        if (rules.weightSite() > 0 && notBlank(study.siteName()) && notBlank(c.siteName())
                && study.siteName().trim().equalsIgnoreCase(c.siteName().trim())) {
            score += rules.weightSite();
            evidence.add("SITE: matches");
        }

        boolean linkedToAnotherStudy = notBlank(c.linkedStudyUid()) && !uidLinked;

        return new Scored(c, score, evidence, uidLinked, idMatch, accessionMatch, identifierConflict,
                demographicMismatch, linkedToAnotherStudy);
    }

    private static boolean crossIdentifierConflict(Scored best, Scored second) {
        return (best.accessionMatch() && !best.idMatch() && second.idMatch() && !second.accessionMatch())
                || (best.idMatch() && !best.accessionMatch() && second.accessionMatch() && !second.idMatch());
    }

    // ------------------------------------------------------------------ comparisons

    enum NameComparison {
        MATCH, DIFFERENT, UNKNOWN
    }

    /** DICOM names are {@code LAST^FIRST^MIDDLE}. Matching is case- and punctuation-insensitive; first names may be an initial. */
    static NameComparison compareNames(String dicomName, String lastName, String firstName) {
        if (!notBlank(dicomName) || !notBlank(lastName)) {
            return NameComparison.UNKNOWN;
        }

        String[] parts = dicomName.split("\\^", -1);
        String dicomLast = letters(parts[0]);
        String dicomFirst = parts.length > 1 ? letters(parts[1]) : "";

        if (dicomLast.isEmpty()) {
            return NameComparison.UNKNOWN;
        }

        if (!dicomLast.equals(letters(lastName))) {
            return NameComparison.DIFFERENT;
        }

        String caseFirst = letters(firstName);

        if (dicomFirst.isEmpty() || caseFirst.isEmpty()) {
            return NameComparison.MATCH; // last name agrees and the other side gives no first name
        }

        return dicomFirst.startsWith(caseFirst) || caseFirst.startsWith(dicomFirst)
                ? NameComparison.MATCH
                : NameComparison.DIFFERENT;
    }

    private static String letters(String value) {
        return value == null ? "" : value.toUpperCase(Locale.ROOT).replaceAll("[^\\p{L}]", "");
    }

    private static String normalizeId(String value) {
        return value.trim().toUpperCase(Locale.ROOT);
    }

    private static String sexCode(String value) {
        String v = value.trim().toUpperCase(Locale.ROOT);

        return v.isEmpty() ? "" : v.substring(0, 1);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}
