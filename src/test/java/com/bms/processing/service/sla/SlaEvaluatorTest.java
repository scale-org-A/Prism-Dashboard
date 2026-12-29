package com.bms.processing.service.sla;

import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.Vendor;
import com.bms.processing.service.sla.BusinessTime.Calendar;
import com.bms.processing.service.sla.SlaEvaluator.Evaluation;
import com.bms.processing.service.sla.SlaEvaluator.State;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SlaEvaluatorTest {

    private static final ZoneId CHICAGO = ZoneId.of("America/Chicago");
    private static final Calendar WEEKDAYS = new Calendar(CHICAGO,
            EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.FRIDAY), LocalTime.of(8, 0), LocalTime.of(17, 0), Set.of());

    private static Instant at(String local) {
        return LocalDateTime.parse(local).atZone(CHICAGO).toInstant();
    }

    private static SlaPolicyEntity policy(SlaStage stage, int hours, ClockMode mode) {
        SlaPolicyEntity p = new SlaPolicyEntity();
        p.setName("test");
        p.setStage(stage);
        p.setTargetMinutes(hours * 60);
        p.setWarningPercent(80);
        p.setClockMode(mode);
        return p;
    }

    // ------------------------------------------------------------ states

    @Test
    void aCaseMovesFromOkToApproachingToOverdueOnTheCalendarClock() {
        SlaPolicyEntity p = policy(SlaStage.PROCESSING, 10, ClockMode.CALENDAR);
        Instant entered = at("2026-10-05T08:00");

        assertEquals(State.OK, SlaEvaluator.evaluate(p, null, entered, Provenance.RECORDED, at("2026-10-05T15:59"), CHICAGO).state());
        Evaluation approaching = SlaEvaluator.evaluate(p, null, entered, Provenance.RECORDED, at("2026-10-05T16:00"), CHICAGO);
        assertEquals(State.APPROACHING, approaching.state(), "80 percent of 10 hours");
        assertEquals(80, approaching.percentUsed());
        Evaluation overdue = SlaEvaluator.evaluate(p, null, entered, Provenance.RECORDED, at("2026-10-05T18:00"), CHICAGO);
        assertEquals(State.OVERDUE, overdue.state());
        assertEquals(at("2026-10-05T18:00"), overdue.deadline());
    }

    @Test
    void businessTimeTargetsDoNotRunOvernightOrAtWeekends() {
        SlaPolicyEntity p = policy(SlaStage.PROCESSING, 8, ClockMode.BUSINESS);
        Instant entered = at("2026-10-09T15:00"); // Friday afternoon

        Evaluation monday = SlaEvaluator.evaluate(p, WEEKDAYS, entered, Provenance.RECORDED, at("2026-10-12T09:00"), CHICAGO);

        assertEquals(State.OK, monday.state(), "2 h Friday + 1 h Monday = 3 of 8 working hours");
        assertEquals(Duration.ofHours(3), monday.elapsed());
        assertEquals(at("2026-10-12T14:00"), monday.deadline(), "Friday 15:00 + 8 working hours");

        assertEquals(State.OVERDUE, SlaEvaluator.evaluate(p, WEEKDAYS, entered, Provenance.RECORDED, at("2026-10-12T14:00"), CHICAGO).state());
    }

    @Test
    void aBusinessTargetWithoutAUsableCalendarIsUnknownNotCalendarTime() {
        SlaPolicyEntity p = policy(SlaStage.PROCESSING, 8, ClockMode.BUSINESS);

        Evaluation e = SlaEvaluator.evaluate(p, null, at("2026-10-05T08:00"), Provenance.RECORDED, at("2026-10-30T08:00"), CHICAGO);

        assertEquals(State.UNKNOWN, e.state());
        assertTrue(e.note().contains("business calendar"));
    }

    @Test
    void anUnrecordedEntryTimeIsUnknownNeverOverdue() {
        Evaluation e = SlaEvaluator.evaluate(policy(SlaStage.ACQUIRED, 1, ClockMode.CALENDAR), null, null, null, at("2026-10-30T08:00"), CHICAGO);

        assertEquals(State.UNKNOWN, e.state());
        assertNull(e.elapsed());
    }

    @Test
    void aDateOnlyEntryUsesTheEndOfThatDaySoItCanOnlyUnderReport() {
        SlaPolicyEntity p = policy(SlaStage.ACQUIRED, 48, ClockMode.CALENDAR);
        Instant dateOnly = at("2026-10-05T00:00");

        // 48 h after the START of Oct 5 would be Oct 7 00:00 (already overdue), but the entry may have been at 23:59 that day, so at Oct 7 23:00 it is only approaching
        Evaluation early = SlaEvaluator.evaluate(p, null, dateOnly, Provenance.DATE_ONLY, at("2026-10-07T23:00"), CHICAGO);
        assertEquals(State.APPROACHING, early.state());
        assertTrue(early.note().contains("end of that day"));

        assertEquals(State.OVERDUE, SlaEvaluator.evaluate(p, null, dateOnly, Provenance.DATE_ONLY, at("2026-10-08T00:00"), CHICAGO).state());
    }

    // ------------------------------------------------------------ finished spans

    @Test
    void aFinishedSpanIsJudgedOnTheClockOfItsPolicy() {
        Metric m = new Metric(Duration.ofHours(30), Duration.ofHours(7), Metric.Basis.KNOWN, Provenance.RECORDED, false, null);

        assertEquals(Boolean.FALSE, SlaEvaluator.met(policy(SlaStage.PROCESSING, 24, ClockMode.CALENDAR), m));
        assertEquals(Boolean.TRUE, SlaEvaluator.met(policy(SlaStage.PROCESSING, 8, ClockMode.BUSINESS), m));
        assertNull(SlaEvaluator.met(policy(SlaStage.PROCESSING, 8, ClockMode.CALENDAR), Metric.unknown("n/a")), "an unknown duration neither met nor missed the target");
    }

    // ------------------------------------------------------------ choosing the policy

    private static SlaPolicyEntity scoped(String name, SlaStage stage, String site, String org, Vendor vendor) {
        SlaPolicyEntity p = policy(stage, 1, ClockMode.CALENDAR);
        p.setName(name);
        p.setSiteName(site);
        p.setOrganization(org);
        p.setVendor(vendor);
        return p;
    }

    @Test
    void theMostSpecificMatchingPolicyWins() {
        SlaPolicyEntity global = scoped("global", SlaStage.PROCESSING, null, null, null);
        SlaPolicyEntity org = scoped("org", SlaStage.PROCESSING, null, "BMS", null);
        SlaPolicyEntity site = scoped("site", SlaStage.PROCESSING, "Main Site", null, null);
        SlaPolicyEntity other = scoped("other site", SlaStage.PROCESSING, "Other Site", null, null);
        List<SlaPolicyEntity> all = List.of(global, org, site, other);

        assertEquals("site", SlaPolicyResolver.resolve(all, SlaStage.PROCESSING, null, "main site", "BMS").orElseThrow().getName());
        assertEquals("org", SlaPolicyResolver.resolve(all, SlaStage.PROCESSING, null, "Unlisted", "bms").orElseThrow().getName());
        assertEquals("global", SlaPolicyResolver.resolve(all, SlaStage.PROCESSING, null, "Unlisted", "PRISM").orElseThrow().getName());
    }

    @Test
    void noMatchMeansNoDeadlineAndDisabledPoliciesAreIgnored() {
        SlaPolicyEntity disabled = scoped("off", SlaStage.PROCESSING, null, null, null);
        disabled.setEnabled(false);

        assertEquals(Optional.empty(), SlaPolicyResolver.resolve(List.of(disabled), SlaStage.PROCESSING, null, "x", "y"));
        assertEquals(Optional.empty(), SlaPolicyResolver.resolve(List.of(scoped("g", SlaStage.PROCESSED, null, null, null)),
                SlaStage.PROCESSING, null, "x", "y"), "a policy for another stage does not apply");
    }

    @Test
    void vendorPoliciesApplyOnlyToTheirVendorAndThePrecisePolicyBeatsTheGeneralOne() {
        SlaPolicyEntity anyVendor = scoped("any vendor", SlaStage.THIRD_PARTY, null, null, null);
        SlaPolicyEntity imeka = scoped("imeka", SlaStage.THIRD_PARTY, null, null, Vendor.IMEKA);
        List<SlaPolicyEntity> all = List.of(anyVendor, imeka);

        assertEquals("imeka", SlaPolicyResolver.resolve(all, SlaStage.THIRD_PARTY, Vendor.IMEKA, "s", "o").orElseThrow().getName());
        assertEquals("any vendor", SlaPolicyResolver.resolve(all, SlaStage.THIRD_PARTY, Vendor.DURAMAP, "s", "o").orElseThrow().getName());
        assertFalse(SlaPolicyResolver.resolve(List.of(imeka), SlaStage.THIRD_PARTY, Vendor.DURAMAP, "s", "o").isPresent());
    }
}
