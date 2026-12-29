package com.bms.processing.service.sla;

import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
import com.bms.processing.service.sla.BusinessTime.Calendar;
import com.bms.processing.service.sla.Metric.Basis;
import com.bms.processing.service.sla.TurnaroundCalculator.Turnaround;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TurnaroundCalculatorTest {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
    private static final Calendar WEEKDAYS = new Calendar(CHICAGO,
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime.of(8, 0), LocalTime.of(17, 0), Set.of());

    private static Instant at(String local) {
        return LocalDateTime.parse(local).atZone(CHICAGO).toInstant();
    }

    private static Transition t(PatientStatus from, PatientStatus to, String local) {
        return new Transition(from, to, at(local), Provenance.RECORDED);
    }

    private static Transition t(PatientStatus from, PatientStatus to, String local, Provenance provenance) {
        return new Transition(from, to, at(local), provenance);
    }

    private static CaseHistory history(PatientStatus current, boolean fromCreation, List<Transition> transitions, List<VendorEvent> vendor) {
        return new CaseHistory(1L, current, transitions, vendor, fromCreation);
    }

    private static final Instant NOW = at("2026-10-20T12:00");

    /** A fully recorded case: created Mon 09:00, acquired Tue 10:00, processing Tue 14:00, processed Thu 09:00, completed Fri 11:00. */
    private static CaseHistory fullyRecorded() {
        return history(PatientStatus.COMPLETED, true, List.of(
                t(null, PatientStatus.UPCOMING, "2026-10-05T09:00"),
                t(PatientStatus.UPCOMING, PatientStatus.ACQUIRED, "2026-10-06T10:00"),
                t(PatientStatus.ACQUIRED, PatientStatus.PROCESSING, "2026-10-06T14:00"),
                t(PatientStatus.PROCESSING, PatientStatus.PROCESSED, "2026-10-08T09:00"),
                t(PatientStatus.PROCESSED, PatientStatus.COMPLETED, "2026-10-09T11:00")), List.of());
    }

    @Test
    void everyStageOfAFullyRecordedCaseIsMeasuredOnTheWallClockAndOnWorkingTime() {
        Turnaround r = TurnaroundCalculator.compute(fullyRecorded(), WEEKDAYS, NOW);

        assertEquals(Duration.ofHours(25), r.timeUpcoming().calendar());
        assertEquals(Duration.ofHours(4), r.timeToStartProcessing().calendar());
        assertEquals(Duration.ofHours(4), r.timeToStartProcessing().business());
        assertEquals(Duration.ofHours(43), r.timeInProcessing().calendar());
        // Tue 14:00-17:00 (3) + Wed 9 + Thu 08:00-09:00 (1) = 13 working hours
        assertEquals(Duration.ofHours(13), r.timeInProcessing().business());
        assertEquals(Duration.ofHours(26), r.timeProcessedToCompleted().calendar());
        // Thu 09:00-17:00 (8) + Fri 08:00-11:00 (3)
        assertEquals(Duration.ofHours(11), r.timeProcessedToCompleted().business());
        assertEquals(Duration.ofHours(73), r.totalTurnaround().calendar(), "Tue 10:00 to Fri 11:00");

        for (Metric m : List.of(r.timeUpcoming(), r.timeToStartProcessing(), r.timeInProcessing(), r.timeProcessedToCompleted(), r.totalTurnaround())) {
            assertEquals(Basis.KNOWN, m.basis());
            assertFalse(m.ongoing());
        }

        assertEquals(Duration.ZERO, r.timeBlockedOrOnHold().calendar(), "a recorded history with no hold means no time on hold");
    }

    @Test
    void withoutACalendarOnlyWallClockTimeIsReported() {
        Turnaround r = TurnaroundCalculator.compute(fullyRecorded(), null, NOW);

        assertEquals(Duration.ofHours(43), r.timeInProcessing().calendar());
        assertNull(r.timeInProcessing().business());
    }

    @Test
    void timeOnHoldIsAddedUpAcrossEveryHoldStatus() {
        CaseHistory h = history(PatientStatus.COMPLETED, true, List.of(
                t(null, PatientStatus.UPCOMING, "2026-10-05T08:00"),
                t(PatientStatus.UPCOMING, PatientStatus.ACQUIRED, "2026-10-05T09:00"),
                t(PatientStatus.ACQUIRED, PatientStatus.PROCESSING, "2026-10-05T10:00"),
                t(PatientStatus.PROCESSING, PatientStatus.ON_HOLD, "2026-10-05T11:00"),
                t(PatientStatus.ON_HOLD, PatientStatus.PROCESSING, "2026-10-05T13:00"),
                t(PatientStatus.PROCESSING, PatientStatus.MISSING_DATA, "2026-10-05T14:00"),
                t(PatientStatus.MISSING_DATA, PatientStatus.PROCESSING, "2026-10-05T14:30"),
                t(PatientStatus.PROCESSING, PatientStatus.PROCESSED, "2026-10-05T16:00"),
                t(PatientStatus.PROCESSED, PatientStatus.COMPLETED, "2026-10-05T16:30")), List.of());

        Turnaround r = TurnaroundCalculator.compute(h, WEEKDAYS, NOW);

        assertEquals(Duration.ofMinutes(150), r.timeBlockedOrOnHold().calendar());
        assertEquals(Duration.ofMinutes(210), r.timeInProcessing().calendar(), "1 h + 2 h + 30 min + 1 h 30 min while in processing");
    }

    // ------------------------------------------------------------ nothing is invented

    @Test
    void aCaseCreatedBeforeHistoryWasRecordedHasUnknownWaitingTimeButKnownLaterStages() {
        CaseHistory h = history(PatientStatus.PROCESSING, false, List.of(
                t(PatientStatus.UPCOMING, PatientStatus.ACQUIRED, "2026-10-06T10:00"),
                t(PatientStatus.ACQUIRED, PatientStatus.PROCESSING, "2026-10-06T14:00")), List.of());

        Turnaround r = TurnaroundCalculator.compute(h, WEEKDAYS, at("2026-10-07T10:00"));

        assertEquals(Basis.UNKNOWN, r.timeUpcoming().basis());
        assertNull(r.timeUpcoming().calendar());
        assertEquals(Duration.ofHours(4), r.timeToStartProcessing().calendar());
        assertEquals(Duration.ofHours(20), r.timeInProcessing().calendar());
        assertTrue(r.timeInProcessing().ongoing(), "still in processing: the duration is so far");
        assertEquals(Basis.PARTIAL, r.timeBlockedOrOnHold().basis(), "no hold is recorded but earlier history is missing");
    }

    @Test
    void aStageWithNoRecordIsUnknownNotZero() {
        CaseHistory h = history(PatientStatus.COMPLETED, false, List.of(
                t(PatientStatus.PROCESSED, PatientStatus.COMPLETED, "2026-10-09T11:00", Provenance.CASE_DATES)), List.of());

        Turnaround r = TurnaroundCalculator.compute(h, WEEKDAYS, NOW);

        assertEquals(Basis.UNKNOWN, r.timeInProcessing().basis());
        assertEquals(Basis.UNKNOWN, r.totalTurnaround().basis());
        assertTrue(r.totalTurnaround().note().contains("images were received"));
        assertNull(r.timeToStartProcessing().calendar());
    }

    @Test
    void aBoundaryThatIsOnlyADateMakesTheFigurePartialAndSaysSo() {
        CaseHistory h = history(PatientStatus.COMPLETED, false, List.of(
                t(null, PatientStatus.ACQUIRED, "2026-10-06T00:00", Provenance.DATE_ONLY),
                t(PatientStatus.PROCESSING, PatientStatus.PROCESSED, "2026-10-08T09:00", Provenance.CASE_DATES),
                t(PatientStatus.PROCESSED, PatientStatus.COMPLETED, "2026-10-09T11:00", Provenance.CASE_DATES)), List.of());

        Turnaround r = TurnaroundCalculator.compute(h, WEEKDAYS, NOW);

        assertEquals(Basis.PARTIAL, r.totalTurnaround().basis());
        assertEquals(Provenance.DATE_ONLY, r.totalTurnaround().weakest());
        assertTrue(r.totalTurnaround().note().contains("only a date"));
        assertEquals(Basis.KNOWN, r.timeProcessedToCompleted().basis(), "the precise stage is still known precisely");
        assertEquals(Provenance.CASE_DATES, r.timeProcessedToCompleted().weakest());
    }

    @Test
    void reconstructedHistoryIsLabelledAsDerived() {
        CaseHistory h = history(PatientStatus.PROCESSED, false, List.of(
                t(PatientStatus.UPCOMING, PatientStatus.ACQUIRED, "2026-10-06T10:00", Provenance.AUDIT_DERIVED),
                t(PatientStatus.ACQUIRED, PatientStatus.PROCESSING, "2026-10-06T14:00", Provenance.AUDIT_DERIVED),
                t(PatientStatus.PROCESSING, PatientStatus.PROCESSED, "2026-10-08T09:00", Provenance.AUDIT_DERIVED)), List.of());

        Metric m = TurnaroundCalculator.compute(h, WEEKDAYS, NOW).timeInProcessing();

        assertEquals(Basis.KNOWN, m.basis());
        assertEquals(Provenance.AUDIT_DERIVED, m.weakest());
        assertTrue(m.note().contains("audit"));
    }

    @Test
    void outOfOrderRecordsAreReportedNotMeasured() {
        CaseHistory h = history(PatientStatus.COMPLETED, false, List.of(
                t(null, PatientStatus.ACQUIRED, "2026-10-09T10:00"),
                t(PatientStatus.PROCESSED, PatientStatus.COMPLETED, "2026-10-06T10:00")), List.of());

        assertEquals(Basis.UNKNOWN, TurnaroundCalculator.compute(h, WEEKDAYS, NOW).totalTurnaround().basis());
    }

    // ------------------------------------------------------------ third parties

    private static VendorEvent v(Vendor vendor, ThirdPartyStatus to, String local) {
        return new VendorEvent(vendor, null, to, at(local), Provenance.RECORDED);
    }

    @Test
    void awaitingThirdPartyIsTheUnionOfTheTimeAnyVendorWasPending() {
        CaseHistory h = history(PatientStatus.PROCESSED, true, List.of(
                t(null, PatientStatus.UPCOMING, "2026-10-05T08:00"),
                t(PatientStatus.UPCOMING, PatientStatus.PROCESSING, "2026-10-05T09:00"),
                t(PatientStatus.PROCESSING, PatientStatus.PROCESSED, "2026-10-05T16:00")),
                List.of(
                        v(Vendor.IMEKA, ThirdPartyStatus.SENT, "2026-10-05T09:30"),
                        v(Vendor.IMEKA, ThirdPartyStatus.COMPLETED, "2026-10-05T12:30"),
                        v(Vendor.DURAMAP, ThirdPartyStatus.SENT, "2026-10-05T11:00"),
                        v(Vendor.DURAMAP, ThirdPartyStatus.COMPLETED, "2026-10-05T14:00")));

        Turnaround r = TurnaroundCalculator.compute(h, WEEKDAYS, NOW);

        assertEquals(Duration.ofMinutes(270), r.timeAwaitingThirdParty().calendar(), "09:30-14:00, overlap counted once");
        assertEquals(Duration.ofHours(3), r.vendorTurnaround().get(Vendor.IMEKA).calendar());
        assertEquals(Duration.ofHours(3), r.vendorTurnaround().get(Vendor.DURAMAP).calendar());
        assertEquals(Basis.UNKNOWN, r.vendorTurnaround().get(Vendor.NEUROREADER).basis());
    }

    @Test
    void aVendorWhoseResultWasNeverRecordedMakesTheFigurePartialOrUnknownNeverInvented() {
        CaseHistory h = history(PatientStatus.COMPLETED, true, List.of(
                t(null, PatientStatus.UPCOMING, "2026-10-05T08:00"),
                t(PatientStatus.UPCOMING, PatientStatus.PROCESSING, "2026-10-05T09:00"),
                t(PatientStatus.PROCESSING, PatientStatus.COMPLETED, "2026-10-06T16:00")),
                List.of(v(Vendor.NEUROREADER, ThirdPartyStatus.SENT, "2026-10-05T10:00")));

        Turnaround r = TurnaroundCalculator.compute(h, WEEKDAYS, NOW);

        assertEquals(Basis.UNKNOWN, r.timeAwaitingThirdParty().basis());
        assertEquals(Basis.UNKNOWN, r.vendorTurnaround().get(Vendor.NEUROREADER).basis());
        assertTrue(r.vendorTurnaround().get(Vendor.NEUROREADER).note().contains("not recorded"));
    }

    @Test
    void aVendorStillPendingOnAnOpenCaseIsMeasuredSoFar() {
        CaseHistory h = history(PatientStatus.PROCESSING, true, List.of(
                t(null, PatientStatus.UPCOMING, "2026-10-05T08:00"),
                t(PatientStatus.UPCOMING, PatientStatus.PROCESSING, "2026-10-05T09:00")),
                List.of(v(Vendor.IMEKA, ThirdPartyStatus.SENT, "2026-10-05T10:00")));

        Turnaround r = TurnaroundCalculator.compute(h, WEEKDAYS, at("2026-10-05T15:00"));

        assertEquals(Duration.ofHours(5), r.vendorTurnaround().get(Vendor.IMEKA).calendar());
        assertTrue(r.vendorTurnaround().get(Vendor.IMEKA).ongoing());
        assertTrue(r.timeAwaitingThirdParty().ongoing());
    }

    @Test
    void aVendorErrorWithNoResultIsNotMeasuredAsATurnaround() {
        CaseHistory h = history(PatientStatus.PROCESSING, true, List.of(
                t(null, PatientStatus.UPCOMING, "2026-10-05T08:00"),
                t(PatientStatus.UPCOMING, PatientStatus.PROCESSING, "2026-10-05T09:00")),
                List.of(v(Vendor.DURAMAP, ThirdPartyStatus.SENT, "2026-10-05T10:00"), v(Vendor.DURAMAP, ThirdPartyStatus.ERROR, "2026-10-05T11:00")));

        Metric m = TurnaroundCalculator.compute(h, WEEKDAYS, at("2026-10-05T15:00")).vendorTurnaround().get(Vendor.DURAMAP);

        assertEquals(Basis.UNKNOWN, m.basis());
        assertTrue(m.note().contains("error"));
    }

    @Test
    void theCurrentStageAndWhenItWasEnteredAreReported() {
        Turnaround r = TurnaroundCalculator.compute(fullyRecorded(), WEEKDAYS, NOW);

        assertEquals(PatientStatus.COMPLETED, r.currentStatus());
        assertEquals(at("2026-10-09T11:00"), r.currentStageEnteredAt());
        assertEquals(Provenance.RECORDED, r.currentStageProvenance());
    }
}
