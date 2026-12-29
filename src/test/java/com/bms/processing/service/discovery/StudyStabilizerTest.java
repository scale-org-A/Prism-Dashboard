package com.bms.processing.service.discovery;

import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.service.discovery.StudyStabilizer.Observation;
import com.bms.processing.service.discovery.StudyStabilizer.Settings;
import com.bms.processing.service.discovery.StudyStabilizer.State;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StudyStabilizerTest {

    private static final Instant T0 = Instant.parse("2026-10-01T08:00:00Z");
    private static final Settings SETTINGS = new Settings(Duration.ofMinutes(10), 2, Duration.ofHours(24));

    private static Observation counts(int series, int instances) {
        return new Observation(series, instances);
    }

    private static Instant at(int minutes) {
        return T0.plus(Duration.ofMinutes(minutes));
    }

    @Test
    void aNewStudyWithCountsStartsStabilizingNeverStable() {
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, SETTINGS, null);

        assertEquals(StudyCompleteness.STABILIZING, state.completeness());
        assertEquals(0, state.stablePolls());
        assertEquals(T0, state.lastChangedAt());
    }

    @Test
    void anArchiveThatReportsNoCountsIsUnverifiedNotStable() {
        State state = StudyStabilizer.firstSeen(new Observation(null, null), T0, SETTINGS, null);
        assertEquals(StudyCompleteness.UNVERIFIED, state.completeness());
        assertTrue(state.basis().contains("did not report instance counts"));

        // and it stays that way however long it is observed
        State later = StudyStabilizer.observe(state, new Observation(null, null), at(600), SETTINGS, null);
        assertEquals(StudyCompleteness.UNVERIFIED, later.completeness());
        assertEquals(0, later.stablePolls());
    }

    @Test
    void stableNeedsBothTheQuietPeriodAndTheRequiredNumberOfPolls() {
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, SETTINGS, null);

        // one unchanged poll after 5 minutes: neither condition is met
        state = StudyStabilizer.observe(state, counts(3, 120), at(5), SETTINGS, null);
        assertEquals(StudyCompleteness.STABILIZING, state.completeness());
        assertEquals(1, state.stablePolls());

        // second unchanged poll but only 8 minutes of quiet: still waiting
        state = StudyStabilizer.observe(state, counts(3, 120), at(8), SETTINGS, null);
        assertEquals(StudyCompleteness.STABILIZING, state.completeness());
        assertEquals(2, state.stablePolls());

        // quiet period reached with enough polls
        state = StudyStabilizer.observe(state, counts(3, 120), at(11), SETTINGS, null);
        assertEquals(StudyCompleteness.STABLE, state.completeness());
        assertTrue(state.basis().contains("not proof"), "the label must not overclaim: " + state.basis());
    }

    @Test
    void enoughQuietTimeButTooFewPollsIsNotStable() {
        Settings threePolls = new Settings(Duration.ofMinutes(10), 3, Duration.ofHours(24));
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, threePolls, null);

        state = StudyStabilizer.observe(state, counts(3, 120), at(30), threePolls, null);

        assertEquals(StudyCompleteness.STABILIZING, state.completeness(), "one poll after a long gap is not three polls");
    }

    @Test
    void aChangeResetsTheQuietPeriodAndThePollCount() {
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, SETTINGS, null);
        state = StudyStabilizer.observe(state, counts(3, 120), at(6), SETTINGS, null);
        state = StudyStabilizer.observe(state, counts(3, 120), at(12), SETTINGS, null);
        assertEquals(StudyCompleteness.STABLE, state.completeness());

        // more images arrive
        state = StudyStabilizer.observe(state, counts(4, 160), at(15), SETTINGS, null);

        assertEquals(StudyCompleteness.STABILIZING, state.completeness(), "a stable study that grows is no longer stable");
        assertEquals(0, state.stablePolls());
        assertEquals(at(15), state.lastChangedAt());
    }

    @Test
    void aSeriesCountChangeAloneCountsAsAChange() {
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, SETTINGS, null);
        state = StudyStabilizer.observe(state, counts(3, 120), at(6), SETTINGS, null);

        state = StudyStabilizer.observe(state, counts(4, 120), at(7), SETTINGS, null);

        assertEquals(0, state.stablePolls());
    }

    @Test
    void aDecreaseIsMentionedInTheBasis() {
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, SETTINGS, null);

        state = StudyStabilizer.observe(state, counts(3, 100), at(5), SETTINGS, null);

        assertEquals(StudyCompleteness.STABILIZING, state.completeness());
        assertTrue(state.basis().contains("decreased from 120 to 100"));
    }

    @Test
    void aStudyThatNeverSettlesBecomesAnIncompleteTransfer() {
        State state = StudyStabilizer.firstSeen(counts(1, 10), T0, SETTINGS, null);

        for (int hour = 1; hour <= 25; hour++) {
            state = StudyStabilizer.observe(state, counts(1, 10 + hour), T0.plus(Duration.ofHours(hour)), SETTINGS, null);
        }

        assertEquals(StudyCompleteness.INCOMPLETE, state.completeness());
        assertTrue(state.basis().contains("has not settled"));
    }

    @Test
    void aSettledStudyBelowTheExpectedInstanceCountIsIncompleteNotStable() {
        State state = StudyStabilizer.firstSeen(counts(3, 90), T0, SETTINGS, 120);
        state = StudyStabilizer.observe(state, counts(3, 90), at(6), SETTINGS, 120);
        state = StudyStabilizer.observe(state, counts(3, 90), at(12), SETTINGS, 120);

        assertEquals(StudyCompleteness.INCOMPLETE, state.completeness());
        assertTrue(state.basis().contains("90 of at least 120"));

        // the same observations with no expectation are simply stable
        State noExpectation = StudyStabilizer.firstSeen(counts(3, 90), T0, SETTINGS, null);
        noExpectation = StudyStabilizer.observe(noExpectation, counts(3, 90), at(6), SETTINGS, null);
        noExpectation = StudyStabilizer.observe(noExpectation, counts(3, 90), at(12), SETTINGS, null);
        assertEquals(StudyCompleteness.STABLE, noExpectation.completeness());
    }

    @Test
    void aStaffStatementSurvivesUnchangedPollsButNotNewImages() {
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, SETTINGS, null);
        State attested = new State(state.seriesCount(), state.instanceCount(), state.firstSeenAt(), state.lastChangedAt(),
                state.stablePolls(), StudyCompleteness.ATTESTED, "Staff stated complete");

        State unchanged = StudyStabilizer.observe(attested, counts(3, 120), at(30), SETTINGS, null);
        assertEquals(StudyCompleteness.ATTESTED, unchanged.completeness());

        State grown = StudyStabilizer.observe(attested, counts(3, 125), at(31), SETTINGS, null);
        assertEquals(StudyCompleteness.STABILIZING, grown.completeness());
        assertTrue(grown.basis().contains("no longer applies"));
    }

    @Test
    void timePassingWithoutAnObservationCanSettleAStudyButNeverInventsCounts() {
        State state = StudyStabilizer.firstSeen(counts(3, 120), T0, SETTINGS, null);
        state = StudyStabilizer.observe(state, counts(3, 120), at(2), SETTINGS, null);
        state = StudyStabilizer.observe(state, counts(3, 120), at(4), SETTINGS, null);
        assertEquals(StudyCompleteness.STABILIZING, state.completeness());

        State later = StudyStabilizer.reevaluate(state, at(15), SETTINGS, null);
        assertEquals(StudyCompleteness.STABLE, later.completeness());

        State unverified = StudyStabilizer.firstSeen(new Observation(null, null), T0, SETTINGS, null);
        assertEquals(StudyCompleteness.UNVERIFIED, StudyStabilizer.reevaluate(unverified, at(600), SETTINGS, null).completeness());
        assertNull(StudyStabilizer.reevaluate(unverified, at(600), SETTINGS, null).instanceCount());
    }
}
