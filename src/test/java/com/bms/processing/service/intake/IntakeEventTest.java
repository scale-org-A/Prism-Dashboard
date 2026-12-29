package com.bms.processing.service.intake;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 10202026 What the relay accepts as a report, and what it refuses before anything is stored. Identifiers and counts only. */
class IntakeEventTest {

    private static final Instant NOW = Instant.parse("2026-10-20T14:00:00Z");
    private static final String STUDY = "1.2.826.0.1.3680043.8.498.1";

    private static IntakeEvent event(String id, String ae, String study, String series, Integer count, Instant at) {
        return new IntakeEvent(id, ae, study, series, count, at);
    }

    private static List<String> problems(IntakeEvent e) {
        return e.problems(NOW, Duration.ofMinutes(10));
    }

    @Test
    void aCompleteReportIsAcceptable() {
        assertTrue(problems(event("evt-1", "BMS_CACHE", STUDY, STUDY + ".1", 12, NOW.minusSeconds(5))).isEmpty());
        assertTrue(problems(event("evt-2", null, STUDY, null, null, NOW)).isEmpty(), "source, series and count are optional");
    }

    @Test
    void theEventIdAndTheStudyUidAndTheTimeAreRequired() {
        List<String> p = problems(event(null, null, null, null, null, null));

        assertTrue(p.stream().anyMatch(s -> s.contains("eventId")), p.toString());
        assertTrue(p.stream().anyMatch(s -> s.contains("studyInstanceUid")), p.toString());
        assertTrue(p.stream().anyMatch(s -> s.contains("eventAt")), p.toString());
    }

    @Test
    void uidsMustBeRealDicomUids() {
        for (String bad : new String[] {"", "abc", "1.2.x", "1..2", "1.2.", ".1.2", "01.2", "1.2 3", "1.2;drop table", "1", "1.2." + "3".repeat(70)}) {
            assertFalse(problems(event("e", null, bad, null, null, NOW)).isEmpty(), "refused: " + bad);
        }

        for (String good : new String[] {"1.2", "1.2.840.10008.5.1.4.1.1.2", "2.25.329800735698586629295641978511506172918", "1.0.5"}) {
            assertTrue(problems(event("e", null, good, null, null, NOW)).isEmpty(), "accepted: " + good);
        }

        assertFalse(problems(event("e", null, STUDY, "not a uid", null, NOW)).isEmpty());
    }

    @Test
    void theSourceAeAndTheEventIdAreHeldToTheirOwnShapes() {
        assertTrue(problems(event("e", "CT 1_A-b.c", STUDY, null, null, NOW)).isEmpty());
        assertFalse(problems(event("e", "A".repeat(17), STUDY, null, null, NOW)).isEmpty(), "an AE title is at most 16 characters");
        assertFalse(problems(event("e", "CT<script>", STUDY, null, null, NOW)).isEmpty());
        assertFalse(problems(event("e e", null, STUDY, null, null, NOW)).isEmpty(), "no spaces in an event id");
        assertFalse(problems(event("x".repeat(101), null, STUDY, null, null, NOW)).isEmpty());
    }

    @Test
    void countsAreBoundedAndATimeInTheFutureIsRefused() {
        assertFalse(problems(event("e", null, STUDY, null, 0, NOW)).isEmpty());
        assertFalse(problems(event("e", null, STUDY, null, -3, NOW)).isEmpty());
        assertFalse(problems(event("e", null, STUDY, null, 2_000_000, NOW)).isEmpty());
        assertTrue(problems(event("e", null, STUDY, null, 1, NOW)).isEmpty());

        assertFalse(problems(event("e", null, STUDY, null, 1, NOW.plus(Duration.ofHours(2)))).isEmpty());
        assertTrue(problems(event("e", null, STUDY, null, 1, NOW.plus(Duration.ofMinutes(5)))).isEmpty(), "a little clock skew is tolerated");
    }

    @Test
    void thereIsNoFieldThatCouldCarryAPatient() {
        // the record is the contract: identifiers, an AE title, a count and a time. Nothing else can be stored by construction.
        assertEquals(List.of("eventId", "sourceAe", "studyInstanceUid", "seriesInstanceUid", "instanceCount", "eventAt"),
                java.util.Arrays.stream(IntakeEvent.class.getRecordComponents()).map(c -> c.getName()).toList());
    }
}
