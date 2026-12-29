package com.bms.processing.service.sla;

import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.sla.BlockedIntervals.Interval;
import com.bms.processing.service.sla.CaseTurnaround.Phase;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.util.List;

import static com.bms.processing.model.PatientStatus.ACQUIRED;
import static com.bms.processing.model.PatientStatus.ON_HOLD;
import static com.bms.processing.model.PatientStatus.PROCESSED;
import static com.bms.processing.model.PatientStatus.PROCESSING;
import static com.bms.processing.model.PatientStatus.UPCOMING;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Case turnaround: started when ACQUIRED, stopped at PROCESSED, 30 operating hours, paused while blocked. The calendar used is
 * the real one (Chicago, 8 to 18, weekdays, federal holidays), so the week of Monday 19 October 2026 (no holiday) is the
 * reference week and Monday 12 October 2026 (Columbus Day) the holiday.
 */
class CaseTurnaroundTest {

    private static Instant at(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, PrismBusinessCalendar.ZONE).toInstant();
    }

    private static Instant oct(int day, int hour) {
        return at(2026, 10, day, hour, 0);
    }

    private static Transition move(PatientStatus from, PatientStatus to, Instant when) {
        return new Transition(from, to, when, Provenance.RECORDED);
    }

    private static Interval blocked(Instant start, Instant end) {
        return new Interval(start, end, false);
    }

    /** Acquired Monday 19 October 08:00. */
    private static List<Transition> acquiredMonday() {
        return List.of(move(UPCOMING, ACQUIRED, oct(19, 8)));
    }

    // ------------------------------------------------------------ the clock

    @Test
    void aCaseThatIsNotAcquiredYetHasNoClock() {
        Result r = CaseTurnaround.compute(UPCOMING, List.of(), List.of(), oct(21, 12));

        assertEquals(Phase.NOT_STARTED, r.phase());
        assertFalse(r.overdue());
        assertNull(r.deadline());
    }

    @Test
    void theClockStartsWhenTheCaseBecomesAcquiredAndTheDeadlineIsThirtyOperatingHoursLater() {
        Result r = CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(), oct(20, 12));

        assertEquals(Phase.RUNNING, r.phase());
        assertEquals(oct(19, 8), r.startedAt());
        assertEquals(Duration.ofHours(14), r.elapsedOperating(), "Monday 10 h + Tuesday 4 h");
        assertEquals(Duration.ofHours(14), r.actionable());
        assertEquals(Duration.ZERO, r.blockedOperating());
        assertEquals(oct(21, 18), r.deadline(), "three business days: Wednesday 6 PM");
        assertFalse(r.overdue());
    }

    @Test
    void theCaseIsOverdueOnlyAfterTheDeadlineHasPassed() {
        assertFalse(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(), oct(21, 18)).overdue(), "at the deadline itself");
        assertTrue(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(), at(2026, 10, 21, 18, 1)).overdue(), "a minute later");
        assertTrue(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(), oct(22, 9)).overdue());
    }

    @Test
    void movingBetweenAcquiredAndProcessingNeverRestartsTheClock() {
        List<Transition> history = List.of(
                move(UPCOMING, ACQUIRED, oct(19, 8)),
                move(ACQUIRED, PROCESSING, oct(20, 9)),
                move(PROCESSING, ACQUIRED, oct(20, 11)),
                move(ACQUIRED, PROCESSING, oct(21, 10)));

        Result r = CaseTurnaround.compute(PROCESSING, history, List.of(), oct(21, 12));

        assertEquals(oct(19, 8), r.startedAt(), "the original acquisition time is kept");
        assertEquals(oct(21, 18), r.deadline());
    }

    @Test
    void aStayInAHoldStatusAndBackDoesNotRestartTheClockEither() {
        List<Transition> history = List.of(
                move(UPCOMING, ACQUIRED, oct(19, 8)),
                move(ACQUIRED, ON_HOLD, oct(19, 12)),
                move(ON_HOLD, PROCESSING, oct(20, 12)));

        assertEquals(oct(19, 8), CaseTurnaround.compute(PROCESSING, history, List.of(), oct(21, 9)).startedAt());
    }

    @Test
    void aCaseSentBackFromProcessedToProcessingBeginsANewCycle() {
        List<Transition> history = List.of(
                move(UPCOMING, ACQUIRED, oct(19, 8)),
                move(PROCESSING, PROCESSED, oct(19, 12)),
                move(PROCESSED, PROCESSING, oct(21, 9)));

        Result r = CaseTurnaround.compute(PROCESSING, history, List.of(), oct(21, 12));

        assertEquals(oct(21, 9), r.startedAt());
        assertEquals(Duration.ofHours(3), r.elapsedOperating());
    }

    @Test
    void aCaseThatSkippedAcquiredStillStartsItsClockWhenProcessingBegins() {
        Result r = CaseTurnaround.compute(PROCESSING, List.of(move(UPCOMING, PROCESSING, oct(19, 9))), List.of(), oct(19, 12));

        assertEquals(oct(19, 9), r.startedAt());
    }

    // ------------------------------------------------------------ stopping

    @Test
    void theClockStopsWhenTheCaseReachesProcessed() {
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, oct(19, 8)), move(PROCESSING, PROCESSED, oct(20, 15)));

        Result r = CaseTurnaround.compute(PROCESSED, history, List.of(), oct(30, 12));

        assertEquals(Phase.DONE, r.phase());
        assertEquals(oct(20, 15), r.stoppedAt());
        assertEquals(Duration.ofHours(17), r.elapsedOperating(), "fixed at the stop, whatever the time now");
        assertEquals(Boolean.TRUE, r.metTarget());
        assertFalse(r.overdue(), "a finished case is never overdue");
    }

    @Test
    void aCaseProcessedAfterTheDeadlineMissedTheTarget() {
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, oct(19, 8)), move(PROCESSING, PROCESSED, oct(23, 10)));

        Result r = CaseTurnaround.compute(PROCESSED, history, List.of(), oct(23, 12));

        assertEquals(Boolean.FALSE, r.metTarget());
        assertEquals(Duration.ofHours(42), r.actionable(), "Monday to Thursday 40 h, plus Friday 2 h");
    }

    @Test
    void aCaseProcessedExactlyAtTheDeadlineMetTheTarget() {
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, oct(19, 8)), move(PROCESSING, PROCESSED, oct(21, 18)));

        assertEquals(Boolean.TRUE, CaseTurnaround.compute(PROCESSED, history, List.of(), oct(22, 9)).metTarget());
    }

    @Test
    void aCompletedCaseKeepsItsProcessedStopTime() {
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, oct(19, 8)), move(PROCESSING, PROCESSED, oct(20, 15)),
                move(PROCESSED, PatientStatus.COMPLETED, oct(26, 10)));

        Result r = CaseTurnaround.compute(PatientStatus.COMPLETED, history, List.of(), oct(30, 12));

        assertEquals(oct(20, 15), r.stoppedAt(), "completion does not move the stop");
    }

    // ------------------------------------------------------------ blocked time

    @Test
    void timeSpentBlockedDoesNotCountAndTheDeadlineMovesBackByThatMuch() {
        // blocked Monday 12:00 to Tuesday 12:00: 6 h Monday + 4 h Tuesday of operating time
        List<Interval> blocks = List.of(blocked(oct(19, 12), oct(20, 12)));

        Result r = CaseTurnaround.compute(ACQUIRED, acquiredMonday(), blocks, oct(21, 18));

        assertEquals(Duration.ofHours(30), r.elapsedOperating());
        assertEquals(Duration.ofHours(10), r.blockedOperating());
        assertEquals(Duration.ofHours(20), r.actionable());
        assertEquals(oct(22, 18), r.deadline(), "ten hours later than without the block");
        assertFalse(r.overdue(), "the original deadline has passed but the actionable one has not");
        assertEquals(oct(19, 8), r.startedAt(), "the acquisition time is retained");
    }

    @Test
    void aCaseBlockedRightNowIsPausedAndNeverOverdue() {
        List<Interval> blocks = List.of(new Interval(oct(19, 14), null, false));

        Result r = CaseTurnaround.compute(ACQUIRED, acquiredMonday(), blocks, oct(23, 12));

        assertEquals(Phase.PAUSED, r.phase());
        assertTrue(r.blockedNow());
        assertFalse(r.overdue(), "four days elapsed, but the clock is paused");
        assertEquals(Duration.ofHours(6), r.actionable(), "only Monday 8 to 2 PM counted");
        assertEquals(oct(27, 16), r.deadline(), "what the deadline would be if the block ended now");
    }

    @Test
    void aCaseAlreadyPastItsDeadlineLeavesTheOverdueQueueTheMomentAnIssueBlocksIt() {
        // due Wednesday 6 PM; overdue on Thursday morning
        assertTrue(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(), oct(22, 9)).overdue());

        // an issue is raised on Thursday at 9 AM, after the deadline: the case can no longer be acted on
        Result blocked = CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(new Interval(oct(22, 9), null, false)), oct(22, 11));

        assertTrue(blocked.blockedNow());
        assertFalse(blocked.overdue(), "excluded from the actionable overdue queue while blocked, even though it was already late");
        assertEquals(Duration.ofHours(31), blocked.actionable(), "Mon to Wed 30 h plus Thursday 8 to 9 AM: the time already used is kept");
        assertEquals(Phase.PAUSED, blocked.phase());

        // when the issue is resolved the case is overdue again, because its 30 hours were already used
        assertTrue(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(new Interval(oct(22, 9), oct(22, 12), false)), oct(22, 13)).overdue());
    }

    @Test
    void theClockResumesWhenTheBlockEndsAndCanThenBecomeOverdue() {
        List<Interval> resolved = List.of(blocked(oct(19, 14), oct(21, 14)));

        assertFalse(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), resolved, oct(22, 9)).overdue());
        assertEquals(oct(23, 18), CaseTurnaround.compute(ACQUIRED, acquiredMonday(), resolved, oct(22, 9)).deadline(),
                "6 h before the block, then Wed 4 h + Thu 10 h + Fri 10 h");
        assertFalse(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), resolved, oct(23, 17)).overdue());
        assertTrue(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), resolved, at(2026, 10, 23, 18, 1)).overdue());
    }

    @Test
    void overlappingBlocksAreCountedOnce() {
        List<Interval> blocks = List.of(blocked(oct(19, 12), oct(20, 12)), blocked(oct(19, 14), oct(20, 9)), blocked(oct(20, 10), oct(20, 15)));

        Result r = CaseTurnaround.compute(ACQUIRED, acquiredMonday(), blocks, oct(21, 18));

        // union: Monday 12:00 to Tuesday 15:00 = 6 h Monday + 7 h Tuesday
        assertEquals(Duration.ofHours(13), r.blockedOperating());
    }

    @Test
    void blockedTimeOutsideOperatingHoursAddsNothing() {
        // Friday evening to Monday morning, before the case's clock even started its working week
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, oct(16, 9)));
        List<Interval> weekend = List.of(blocked(oct(16, 19), oct(19, 7)));

        Result r = CaseTurnaround.compute(ACQUIRED, history, weekend, oct(19, 12));

        assertEquals(Duration.ZERO, r.blockedOperating());
        assertEquals(Duration.ofHours(13), r.actionable(), "Friday 9 h + Monday 4 h");
    }

    @Test
    void aBlockThatBeganBeforeTheCaseWasAcquiredOnlyCountsFromAcquisition() {
        List<Interval> blocks = List.of(blocked(oct(19, 6), oct(19, 9)));

        assertEquals(Duration.ofHours(1), CaseTurnaround.compute(ACQUIRED, acquiredMonday(), blocks, oct(19, 12)).blockedOperating());
    }

    @Test
    void aBlockThatEndedAfterTheCaseWasProcessedDoesNotChangeAFinishedCase() {
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, oct(19, 8)), move(PROCESSING, PROCESSED, oct(20, 12)));
        List<Interval> blocks = List.of(blocked(oct(20, 14), oct(21, 14)));

        Result r = CaseTurnaround.compute(PROCESSED, history, blocks, oct(30, 12));

        assertEquals(Duration.ZERO, r.blockedOperating());
        assertEquals(Duration.ofHours(14), r.actionable());
    }

    @Test
    void aDerivedBlockIsFlaggedSoReportsCanSayItIsNotRecorded() {
        List<Interval> blocks = List.of(new Interval(oct(19, 12), oct(19, 16), true));

        assertTrue(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), blocks, oct(20, 9)).blockedDerived());
        assertFalse(CaseTurnaround.compute(ACQUIRED, acquiredMonday(), List.of(blocked(oct(19, 12), oct(19, 16))), oct(20, 9)).blockedDerived());
    }

    // ------------------------------------------------------------ calendar effects

    @Test
    void weekendsAndHolidaysDoNotRunTheClock() {
        // acquired Friday 9 October 3 PM; Monday 12 October is Columbus Day
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, oct(9, 15)));

        Result r = CaseTurnaround.compute(ACQUIRED, history, List.of(), at(2026, 10, 13, 9, 0));

        assertEquals(Duration.ofHours(4), r.elapsedOperating(), "Friday 3 h + Tuesday 1 h");
        assertEquals(oct(15, 15), r.deadline(), "Fri 3 h, Tue 10 h, Wed 10 h, Thu 7 h");
    }

    @Test
    void thirtyOperatingHoursAcrossTheSpringClockChangeEndOnWednesdayAfternoon() {
        List<Transition> history = List.of(move(UPCOMING, ACQUIRED, at(2027, 3, 12, 14, 0)));

        Result r = CaseTurnaround.compute(ACQUIRED, history, List.of(), at(2027, 3, 12, 15, 0));

        assertEquals(at(2027, 3, 17, 14, 0), r.deadline());
    }

    // ------------------------------------------------------------ nothing is invented

    @Test
    void aCaseInProgressWithNoRecordedStartCannotBeJudged() {
        Result r = CaseTurnaround.compute(PROCESSING, List.of(), List.of(), oct(30, 12));

        assertEquals(Phase.UNKNOWN, r.phase());
        assertFalse(r.overdue(), "never reported overdue on an unknown start");
        assertNull(r.deadline());
    }

    @Test
    void aFinishedCaseWithNoRecordedStopCannotBeJudged() {
        Result r = CaseTurnaround.compute(PROCESSED, acquiredMonday(), List.of(), oct(30, 12));

        assertEquals(Phase.UNKNOWN, r.phase());
        assertNull(r.metTarget());
    }

    @Test
    void transitionsInAnyOrderGiveTheSameAnswer() {
        List<Transition> shuffled = List.of(move(ACQUIRED, PROCESSING, oct(20, 9)), move(UPCOMING, ACQUIRED, oct(19, 8)));

        assertEquals(oct(19, 8), CaseTurnaround.compute(PROCESSING, shuffled, List.of(), oct(20, 12)).startedAt());
    }
}
