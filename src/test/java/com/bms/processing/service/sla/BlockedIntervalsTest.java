package com.bms.processing.service.sla;

import com.bms.processing.service.sla.BlockedIntervals.Interval;
import com.bms.processing.service.sla.BlockedIntervals.IssueFact;
import com.bms.processing.service.sla.BlockedIntervals.Recorded;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Turning recorded blocks and issue timestamps into a clean list of intervals. */
class BlockedIntervalsTest {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");

    private static Instant t(int day, int hour) {
        return Instant.parse("2026-10-" + String.format("%02d", day) + "T" + String.format("%02d", hour) + ":00:00Z");
    }

    private static LocalDateTime local(int day, int hour) {
        return LocalDateTime.of(2026, 10, day, hour, 0);
    }

    // ------------------------------------------------------------ effective

    @Test
    void recordedIntervalsAreUsedAsRecorded() {
        List<Interval> result = BlockedIntervals.effective(List.of(new Recorded(1L, t(19, 10), t(20, 10))),
                List.of(new IssueFact(1L, true, false, local(19, 5), local(20, 5))), CHICAGO);

        assertEquals(List.of(new Interval(t(19, 10), t(20, 10), false)), result, "the issue's own zoneless times are not consulted");
    }

    @Test
    void aBlockingIssueWithNoRecordIsDerivedFromItsOwnTimesInTheGivenZone() {
        List<Interval> result = BlockedIntervals.effective(List.of(),
                List.of(new IssueFact(7L, true, false, local(19, 8), local(19, 12))), CHICAGO);

        // 8:00 and 12:00 Chicago time in October (UTC-5) are 13:00 and 17:00 UTC
        assertEquals(List.of(new Interval(Instant.parse("2026-10-19T13:00:00Z"), Instant.parse("2026-10-19T17:00:00Z"), true)), result);
    }

    @Test
    void anActiveBlockingIssueWithNoRecordIsDerivedAsOpen() {
        List<Interval> result = BlockedIntervals.effective(List.of(), List.of(new IssueFact(7L, true, true, local(19, 8), null)), CHICAGO);

        assertEquals(1, result.size());
        assertNull(result.get(0).end());
        assertTrue(result.get(0).derived());
    }

    @Test
    void anIssueThatNeverBlockedOrWithoutACreatedTimeAddsNothing() {
        List<Interval> result = BlockedIntervals.effective(List.of(), List.of(
                new IssueFact(1L, false, true, local(19, 8), null),
                new IssueFact(2L, true, true, null, null)), CHICAGO);

        assertTrue(result.isEmpty());
    }

    @Test
    void aResolvedIssueThatEndedNoLaterThanItStartedAddsNothing() {
        assertTrue(BlockedIntervals.effective(List.of(), List.of(new IssueFact(1L, true, false, local(19, 8), local(19, 8))), CHICAGO).isEmpty());
    }

    @Test
    void anIssueWithARecordIsNotDerivedAgainEvenIfItsRecordsAreAllClosed() {
        List<Interval> result = BlockedIntervals.effective(List.of(new Recorded(1L, t(19, 10), t(19, 12))),
                List.of(new IssueFact(1L, true, true, local(19, 5), null)), CHICAGO);

        assertEquals(1, result.size());
        assertFalse(result.get(0).derived());
    }

    // ------------------------------------------------------------ merge

    @Test
    void overlappingAndTouchingIntervalsBecomeOne() {
        List<Interval> merged = BlockedIntervals.merge(List.of(
                new Interval(t(19, 10), t(19, 14), false),
                new Interval(t(19, 12), t(19, 16), false),
                new Interval(t(19, 16), t(19, 18), false),
                new Interval(t(20, 10), t(20, 11), false)), t(30, 0));

        assertEquals(List.of(new Interval(t(19, 10), t(19, 18), false), new Interval(t(20, 10), t(20, 11), false)), merged);
    }

    @Test
    void anOpenIntervalIsClosedAtNowAndOneContainedInAnotherDisappears() {
        List<Interval> merged = BlockedIntervals.merge(List.of(
                new Interval(t(19, 10), null, false),
                new Interval(t(19, 11), t(19, 12), false)), t(19, 20));

        assertEquals(List.of(new Interval(t(19, 10), t(19, 20), false)), merged);
    }

    @Test
    void anIntervalFromTheFutureOrOfZeroLengthIsDropped() {
        List<Interval> merged = BlockedIntervals.merge(List.of(
                new Interval(t(25, 10), null, false),
                new Interval(t(19, 10), t(19, 10), false)), t(19, 20));

        assertTrue(merged.isEmpty());
    }

    @Test
    void aMergedIntervalIsDerivedOnlyWhenEveryPartOfItIs() {
        List<Interval> merged = BlockedIntervals.merge(List.of(
                new Interval(t(19, 10), t(19, 14), true),
                new Interval(t(19, 12), t(19, 16), false)), t(30, 0));

        assertFalse(merged.get(0).derived());
    }

    // ------------------------------------------------------------ open now

    @Test
    void aCaseIsBlockedNowOnlyWhenAnIntervalIsStillOpen() {
        assertTrue(BlockedIntervals.openNow(List.of(new Interval(t(19, 10), null, false)), t(19, 12)));
        assertFalse(BlockedIntervals.openNow(List.of(new Interval(t(19, 10), t(19, 11), false)), t(19, 12)));
        assertFalse(BlockedIntervals.openNow(List.of(new Interval(t(25, 10), null, false)), t(19, 12)), "not started yet");
        assertFalse(BlockedIntervals.openNow(List.of(), t(19, 12)));
    }
}
