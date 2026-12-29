package com.bms.processing.service.discovery;

import com.bms.processing.model.StudyCompleteness;

import java.time.Duration;
import java.time.Instant;

/**
 * Decides how much is known about whether a study has finished arriving, from observed instance counts and a quiet
 * period. Pure: no I/O, no clock of its own.
 *
 * A study whose counts have stopped changing is called STABLE, never "complete": an archive can pause between
 * series. When the archive reports no counts at all the answer is UNVERIFIED and stays so; nothing is assumed.
 */
public final class StudyStabilizer {

    private StudyStabilizer() {
    }

    public record Settings(Duration quietPeriod, int requiredStablePolls, Duration maxStabilization) {
    }

    public record Observation(Integer seriesCount, Integer instanceCount) {
    }

    /** Everything the stabiliser needs to remember between polls. */
    public record State(
            Integer seriesCount,
            Integer instanceCount,
            Instant firstSeenAt,
            Instant lastChangedAt,
            int stablePolls,
            StudyCompleteness completeness,
            String basis
    ) {
    }

    public static State firstSeen(Observation observation, Instant now, Settings settings, Integer expectedInstances) {
        State initial = new State(
                observation.seriesCount(), observation.instanceCount(), now, now, 0,
                StudyCompleteness.UNVERIFIED, null);

        if (observation.instanceCount() == null) {
            return withUnverified(initial);
        }

        return evaluate(initial, now, settings, expectedInstances);
    }

    /** A poll saw the study again. */
    public static State observe(State previous, Observation observation, Instant now, Settings settings, Integer expectedInstances) {
        if (observation.instanceCount() == null) {
            // The archive stopped reporting counts (or never did): nothing can be judged from it.
            return withUnverified(new State(
                    observation.seriesCount(), null, previous.firstSeenAt(), previous.lastChangedAt(), 0,
                    StudyCompleteness.UNVERIFIED, null));
        }

        boolean changed = previous.instanceCount() == null
                || !previous.instanceCount().equals(observation.instanceCount())
                || (observation.seriesCount() != null && !observation.seriesCount().equals(previous.seriesCount()));

        if (changed) {
            boolean wasAttested = previous.completeness() == StudyCompleteness.ATTESTED;
            String note = null;

            if (wasAttested) {
                note = "Images arrived after staff stated the study was complete; the statement no longer applies.";
            } else if (previous.instanceCount() != null && observation.instanceCount() < previous.instanceCount()) {
                note = "The instance count decreased from " + previous.instanceCount() + " to "
                        + observation.instanceCount() + ".";
            }

            State moved = new State(
                    observation.seriesCount(), observation.instanceCount(), previous.firstSeenAt(), now, 0,
                    StudyCompleteness.STABILIZING, null);

            State evaluated = evaluate(moved, now, settings, expectedInstances);

            return note == null ? evaluated : new State(
                    evaluated.seriesCount(), evaluated.instanceCount(), evaluated.firstSeenAt(), evaluated.lastChangedAt(),
                    evaluated.stablePolls(), evaluated.completeness(), note + " " + evaluated.basis());
        }

        State same = new State(
                previous.seriesCount(), previous.instanceCount(), previous.firstSeenAt(), previous.lastChangedAt(),
                previous.stablePolls() + 1, previous.completeness(), previous.basis());

        if (previous.completeness() == StudyCompleteness.ATTESTED) {
            return same; // staff statement stands while nothing changes
        }

        return evaluate(same, now, settings, expectedInstances);
    }

    /** Time passed without a new observation (for example the study left the polled date window). */
    public static State reevaluate(State previous, Instant now, Settings settings, Integer expectedInstances) {
        if (previous.instanceCount() == null || previous.completeness() == StudyCompleteness.ATTESTED) {
            return previous;
        }

        return evaluate(previous, now, settings, expectedInstances);
    }

    // ------------------------------------------------------------------ internals

    private static State evaluate(State state, Instant now, Settings settings, Integer expectedInstances) {
        Duration quiet = Duration.between(state.lastChangedAt(), now);
        Duration age = Duration.between(state.firstSeenAt(), now);

        boolean settled = state.stablePolls() >= settings.requiredStablePolls()
                && quiet.compareTo(settings.quietPeriod()) >= 0;

        if (settled) {
            if (expectedInstances != null && state.instanceCount() < expectedInstances) {
                return withCompleteness(state, StudyCompleteness.INCOMPLETE,
                        "Unchanged for " + describe(quiet) + " but only " + state.instanceCount()
                                + " of at least " + expectedInstances + " expected instances are present.");
            }

            return withCompleteness(state, StudyCompleteness.STABLE,
                    "The instance count has not changed for " + describe(quiet) + " over " + state.stablePolls()
                            + " polls. Stable is evidence that the transfer has paused, not proof that every image arrived.");
        }

        if (age.compareTo(settings.maxStabilization()) >= 0) {
            return withCompleteness(state, StudyCompleteness.INCOMPLETE,
                    "Still changing " + describe(age) + " after it was first seen; the transfer has not settled.");
        }

        return withCompleteness(state, StudyCompleteness.STABILIZING,
                "Waiting for the count to stay unchanged for " + describe(settings.quietPeriod())
                        + " over " + settings.requiredStablePolls() + " polls (unchanged for " + describe(quiet)
                        + ", " + state.stablePolls() + " polls).");
    }

    private static State withUnverified(State state) {
        return withCompleteness(state, StudyCompleteness.UNVERIFIED,
                "The archive did not report instance counts, so completeness cannot be judged. "
                        + "A person can state that the study is complete.");
    }

    private static State withCompleteness(State state, StudyCompleteness completeness, String basis) {
        return new State(
                state.seriesCount(), state.instanceCount(), state.firstSeenAt(), state.lastChangedAt(),
                state.stablePolls(), completeness, basis);
    }

    static String describe(Duration duration) {
        long minutes = duration.toMinutes();

        if (minutes < 1) {
            return duration.toSeconds() + " s";
        }

        if (minutes < 120) {
            return minutes + " min";
        }

        return duration.toHours() + " h";
    }
}
