package com.bms.processing.service.protocol;

import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.model.ValidationEvidence;
import com.bms.processing.model.ValidationResult;
import com.bms.processing.service.discovery.SeriesData;
import com.bms.processing.service.protocol.ProtocolEvaluator.Evaluation;
import com.bms.processing.service.protocol.ProtocolEvaluator.RequirementFinding;
import com.bms.processing.service.protocol.ProtocolEvaluator.Status;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The evaluator's rules, one at a time. Synthetic series only. */
class ProtocolEvaluatorTest {

    private static ProtocolRuleEntity rule() {
        ProtocolRuleEntity r = new ProtocolRuleEntity();
        r.setName("Brain MRI");

        return r;
    }

    private static ProtocolRequirementEntity req(String name, ProtocolAttribute attribute, String pattern, int min, Integer max, RequirementSeverity severity) {
        ProtocolRequirementEntity r = new ProtocolRequirementEntity();
        r.setName(name);
        r.setAttribute(attribute);
        r.setPattern(pattern);
        r.setMinCount(min);
        r.setMaxCount(max);
        r.setSeverity(severity);

        return r;
    }

    private static ProtocolRequirementEntity t1() {
        return req("T1 anatomical", ProtocolAttribute.SERIES_DESCRIPTION, "*MPRAGE*", 1, null, RequirementSeverity.BLOCKING);
    }

    private static ProtocolRequirementEntity flair() {
        return req("FLAIR", ProtocolAttribute.SERIES_DESCRIPTION, "*FLAIR*", 1, null, RequirementSeverity.BLOCKING);
    }

    private static SeriesData series(int number, String description) {
        return new SeriesData("1.2.3." + number, number, "MR", description, null, null, null, 100);
    }

    private static SeriesData series(int number, String description, String protocol, String sequence, String manufacturer) {
        return new SeriesData("1.2.3." + number, number, "MR", description, protocol, sequence, manufacturer, 100);
    }

    // ------------------------------------------------------------ the four results

    @Test
    void everyBlockingRequirementMetIsAPassBasedOnNamesOnly() {
        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(t1(), flair()), List.of(series(1, "SAG T1 MPRAGE"), series(2, "AX FLAIR")));

        assertEquals(ValidationResult.PASS, e.result());
        assertEquals(ValidationEvidence.DESCRIPTION_ONLY, e.evidence(), "a name match is never presented as verified acquisition");
        assertTrue(e.requirements().stream().allMatch(f -> f.status() == Status.MET));
        assertEquals(List.of("#1 SAG T1 MPRAGE"), e.requirements().get(0).matchedSeries());
    }

    @Test
    void aMissingBlockingSeriesFailsWhenTheArchiveReportedEverySeriesName() {
        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(t1(), flair()), List.of(series(1, "SAG T1 MPRAGE"), series(2, "LOCALIZER")));

        assertEquals(ValidationResult.FAIL, e.result());
        RequirementFinding flairFinding = e.requirements().get(1);
        assertEquals(Status.NOT_MET, flairFinding.status());
        assertEquals("Found 0, at least 1 needed.", flairFinding.note());
    }

    @Test
    void aMissingAdvisorySeriesOnlyWarns() {
        ProtocolRequirementEntity optional = req("DWI", ProtocolAttribute.SERIES_DESCRIPTION, "*DWI*", 1, null, RequirementSeverity.ADVISORY);

        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(t1(), optional), List.of(series(1, "T1 MPRAGE")));

        assertEquals(ValidationResult.WARNING, e.result());
    }

    @Test
    void noSeriesDataAtAllIsUnknownNeverAFailureOrAPass() {
        assertNothingKnown(ProtocolEvaluator.evaluate(rule(), List.of(t1()), List.of()));
        assertNothingKnown(ProtocolEvaluator.evaluate(rule(), List.of(t1()), null));
    }

    private static void assertNothingKnown(Evaluation e) {
        assertEquals(ValidationResult.UNKNOWN, e.result());
        assertEquals(ValidationEvidence.NONE, e.evidence());
        assertEquals(0, e.seriesCount());
    }

    // ------------------------------------------------------------ missing data is not a failure

    @Test
    void anAttributeTheArchiveDoesNotReportMakesTheRequirementIndeterminate() {
        ProtocolRequirementEntity sequence = req("MPRAGE sequence", ProtocolAttribute.SEQUENCE_NAME, "*tfl3d*", 1, null, RequirementSeverity.BLOCKING);

        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(sequence), List.of(series(1, "T1 MPRAGE"), series(2, "FLAIR")));

        assertEquals(ValidationResult.UNKNOWN, e.result(), "sequence names were not reported, so nothing can be concluded");
        assertEquals(Status.INDETERMINATE, e.requirements().get(0).status());
        assertTrue(e.requirements().get(0).note().contains("does not report sequence name"));
    }

    @Test
    void partialReportingWithAShortfallIsIndeterminateBecauseTheMissingMatchMayBeAmongTheOthers() {
        ProtocolRequirementEntity protocol = req("Protocol", ProtocolAttribute.PROTOCOL_NAME, "BRAIN_STD", 1, null, RequirementSeverity.BLOCKING);
        List<SeriesData> mixed = List.of(series(1, "A", "OTHER", null, null), series(2, "B", null, null, null));

        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(protocol), mixed);

        assertEquals(Status.INDETERMINATE, e.requirements().get(0).status());
        assertEquals(ValidationResult.UNKNOWN, e.result());
    }

    @Test
    void partialReportingIsEnoughWhenTheRequirementIsAlreadyMet() {
        ProtocolRequirementEntity protocol = req("Protocol", ProtocolAttribute.PROTOCOL_NAME, "BRAIN_STD", 1, null, RequirementSeverity.BLOCKING);
        List<SeriesData> mixed = List.of(series(1, "A", "BRAIN_STD", null, null), series(2, "B", null, null, null));

        assertEquals(ValidationResult.PASS, ProtocolEvaluator.evaluate(rule(), List.of(protocol), mixed).result());
    }

    @Test
    void aFailureBeatsAnUnknown() {
        ProtocolRequirementEntity sequence = req("Sequence", ProtocolAttribute.SEQUENCE_NAME, "*x*", 1, null, RequirementSeverity.BLOCKING);

        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(sequence, flair()), List.of(series(1, "T1 MPRAGE")));

        assertEquals(ValidationResult.FAIL, e.result());
    }

    @Test
    void anAdvisoryRequirementThatCannotBeJudgedOnlyWarns() {
        ProtocolRequirementEntity sequence = req("Sequence", ProtocolAttribute.SEQUENCE_NAME, "*x*", 1, null, RequirementSeverity.ADVISORY);

        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(t1(), sequence), List.of(series(1, "T1 MPRAGE")));

        assertEquals(ValidationResult.WARNING, e.result());
    }

    // ------------------------------------------------------------ counts and bounds

    @Test
    void tooManyMatchesIsNotMetWhenAMaximumIsSet() {
        ProtocolRequirementEntity one = req("Exactly one T1", ProtocolAttribute.SERIES_DESCRIPTION, "*MPRAGE*", 1, 1, RequirementSeverity.BLOCKING);

        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(one), List.of(series(1, "T1 MPRAGE"), series(2, "T1 MPRAGE repeat")));

        assertEquals(ValidationResult.FAIL, e.result());
        assertEquals("Found 2, at most 1 allowed.", e.requirements().get(0).note());
    }

    @Test
    void aMinimumOfSeveralIsCounted() {
        ProtocolRequirementEntity three = req("Three BOLD runs", ProtocolAttribute.SERIES_DESCRIPTION, "*BOLD*", 3, null, RequirementSeverity.BLOCKING);

        assertEquals(ValidationResult.FAIL, ProtocolEvaluator.evaluate(rule(), List.of(three),
                List.of(series(1, "BOLD run1"), series(2, "BOLD run2"), series(3, "T1"))).result());
        assertEquals(ValidationResult.PASS, ProtocolEvaluator.evaluate(rule(), List.of(three),
                List.of(series(1, "BOLD run1"), series(2, "BOLD run2"), series(3, "BOLD run3"))).result());
    }

    @Test
    void aMinimumOfZeroNeverFails() {
        ProtocolRequirementEntity optionalCount = req("Optional", ProtocolAttribute.SERIES_DESCRIPTION, "*DWI*", 0, 2, RequirementSeverity.BLOCKING);

        assertEquals(ValidationResult.PASS, ProtocolEvaluator.evaluate(rule(), List.of(optionalCount), List.of(series(1, "T1"))).result());
    }

    @Test
    void aSeriesCountOutsideTheRulesBoundsWarns() {
        ProtocolRuleEntity bounded = rule();
        bounded.setMinSeries(3);
        bounded.setMaxSeries(4);

        assertEquals(ValidationResult.WARNING, ProtocolEvaluator.evaluate(bounded, List.of(t1()), List.of(series(1, "T1 MPRAGE"))).result());
        assertEquals(ValidationResult.PASS, ProtocolEvaluator.evaluate(bounded, List.of(t1()),
                List.of(series(1, "T1 MPRAGE"), series(2, "a"), series(3, "b"))).result());
        assertEquals(ValidationResult.WARNING, ProtocolEvaluator.evaluate(bounded, List.of(t1()),
                List.of(series(1, "T1 MPRAGE"), series(2, "a"), series(3, "b"), series(4, "c"), series(5, "d"))).result());
    }

    @Test
    void aRuleWithNothingToCheckIsUnknownNotAPass() {
        Evaluation e = ProtocolEvaluator.evaluate(rule(), List.of(), List.of(series(1, "anything")));

        assertEquals(ValidationResult.UNKNOWN, e.result());
        assertTrue(e.notes().get(0).contains("nothing to check"));
    }

    // ------------------------------------------------------------ unexpected series

    @Test
    void unexpectedSeriesAreReportedOnlyWhenTheRuleAsksForIt() {
        List<SeriesData> data = List.of(series(1, "T1 MPRAGE"), series(2, "AX FLAIR"), series(3, "SURPRISE"));
        ProtocolRuleEntity strict = rule();
        strict.setFlagUnexpected(true);

        Evaluation lenient = ProtocolEvaluator.evaluate(rule(), List.of(t1(), flair()), data);
        Evaluation flagged = ProtocolEvaluator.evaluate(strict, List.of(t1(), flair()), data);

        assertEquals(ValidationResult.PASS, lenient.result());
        assertTrue(lenient.unexpectedSeries().isEmpty());
        assertEquals(ValidationResult.WARNING, flagged.result());
        assertEquals(List.of("#3 SURPRISE"), flagged.unexpectedSeries());
    }

    @Test
    void unexpectedSeriesAreNotGuessedWhenARequirementCouldNotBeJudged() {
        ProtocolRuleEntity strict = rule();
        strict.setFlagUnexpected(true);
        ProtocolRequirementEntity advisoryUnknown = req("Seq", ProtocolAttribute.SEQUENCE_NAME, "*x*", 1, null, RequirementSeverity.ADVISORY);

        Evaluation e = ProtocolEvaluator.evaluate(strict, List.of(t1(), advisoryUnknown), List.of(series(1, "T1 MPRAGE"), series(2, "OTHER")));

        assertTrue(e.unexpectedSeries().isEmpty());
        assertTrue(e.notes().stream().anyMatch(n -> n.contains("Unexpected series were not checked")));
    }

    // ------------------------------------------------------------ evidence

    @Test
    void anAcquisitionAttributeRaisesTheEvidenceLevelAndANameAloneDoesNot() {
        ProtocolRequirementEntity byManufacturer = req("Siemens", ProtocolAttribute.MANUFACTURER, "SIEMENS*", 1, null, RequirementSeverity.BLOCKING);
        ProtocolRequirementEntity bySequence = req("3D GRE", ProtocolAttribute.SEQUENCE_NAME, "*tfl3d*", 1, null, RequirementSeverity.BLOCKING);
        List<SeriesData> data = List.of(series(1, "T1 MPRAGE", null, "*tfl3d1", "SIEMENS"));

        assertEquals(ValidationEvidence.HEADER_ATTRIBUTES, ProtocolEvaluator.evaluate(rule(), List.of(t1(), byManufacturer), data).evidence());
        assertEquals(ValidationEvidence.HEADER_ATTRIBUTES, ProtocolEvaluator.evaluate(rule(), List.of(bySequence), data).evidence());
        assertEquals(ValidationEvidence.DESCRIPTION_ONLY, ProtocolEvaluator.evaluate(rule(), List.of(t1()), data).evidence());
    }

    // ------------------------------------------------------------ fingerprint

    @Test
    void theFingerprintIgnoresOrderAndChangesWhenAnythingReportedChanges() {
        List<SeriesData> a = List.of(series(1, "T1"), series(2, "FLAIR"));
        List<SeriesData> reordered = new ArrayList<>(List.of(series(2, "FLAIR"), series(1, "T1")));
        List<SeriesData> renamed = List.of(series(1, "T1"), series(2, "FLAIR 2"));
        List<SeriesData> moreImages = List.of(series(1, "T1"), new SeriesData("1.2.3.2", 2, "MR", "FLAIR", null, null, null, 101));

        assertEquals(ProtocolEvaluator.fingerprint(a), ProtocolEvaluator.fingerprint(reordered));
        assertNotEquals(ProtocolEvaluator.fingerprint(a), ProtocolEvaluator.fingerprint(renamed));
        assertNotEquals(ProtocolEvaluator.fingerprint(a), ProtocolEvaluator.fingerprint(moreImages));
        assertEquals(64, ProtocolEvaluator.fingerprint(a).length());
    }
}
