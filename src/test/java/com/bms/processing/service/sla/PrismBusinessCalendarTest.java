package com.bms.processing.service.sla;

import com.bms.processing.service.sla.PrismBusinessCalendar.Window;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Prism's operating schedule: Monday to Friday, 8 AM to 6 PM Central, observed federal holidays closed. */
class PrismBusinessCalendarTest {

    private static Instant at(int y, int m, int d, int h, int min) {
        return ZonedDateTime.of(y, m, d, h, min, 0, 0, PrismBusinessCalendar.ZONE).toInstant();
    }

    // ------------------------------------------------------------ opening hours

    @Test
    void theDayOpensAtEightAndClosesAtSixWithTheOpeningInstantInsideAndTheClosingOutside() {
        // Wednesday 14 October 2026
        assertFalse(PrismBusinessCalendar.isOpen(at(2026, 10, 14, 7, 59)));
        assertTrue(PrismBusinessCalendar.isOpen(at(2026, 10, 14, 8, 0)));
        assertTrue(PrismBusinessCalendar.isOpen(at(2026, 10, 14, 17, 59)));
        assertFalse(PrismBusinessCalendar.isOpen(at(2026, 10, 14, 18, 0)), "6:00 PM exactly is already after hours");
    }

    @Test
    void weekendsAndObservedHolidaysAreClosed() {
        assertFalse(PrismBusinessCalendar.isOpen(at(2026, 10, 17, 10, 0)), "Saturday");
        assertFalse(PrismBusinessCalendar.isOpen(at(2026, 10, 18, 10, 0)), "Sunday");
        assertFalse(PrismBusinessCalendar.isOpen(at(2026, 10, 12, 10, 0)), "Columbus Day");
        assertFalse(PrismBusinessCalendar.isOpen(at(2026, 7, 3, 10, 0)), "4 July 2026 is observed on Friday 3 July");
        assertTrue(PrismBusinessCalendar.isOpen(at(2026, 7, 6, 10, 0)), "the Monday after is an ordinary day");
    }

    @Test
    void theNextOpeningIsNowWhenOpenOtherwiseTheNextBusinessDaysEightAm() {
        assertEquals(at(2026, 10, 14, 11, 0), PrismBusinessCalendar.nextOpening(at(2026, 10, 14, 11, 0)));
        assertEquals(at(2026, 10, 14, 8, 0), PrismBusinessCalendar.nextOpening(at(2026, 10, 14, 6, 30)), "before opening, the same day");
        assertEquals(at(2026, 10, 15, 8, 0), PrismBusinessCalendar.nextOpening(at(2026, 10, 14, 19, 0)), "after closing, the next day");
        assertEquals(at(2026, 10, 19, 8, 0), PrismBusinessCalendar.nextOpening(at(2026, 10, 16, 19, 0)), "Friday evening: Monday");
        assertEquals(at(2026, 10, 19, 8, 0), PrismBusinessCalendar.nextOpening(at(2026, 10, 17, 12, 0)), "Saturday: Monday");
        assertEquals(at(2026, 10, 13, 8, 0), PrismBusinessCalendar.nextOpening(at(2026, 10, 10, 12, 0)), "Saturday before Columbus Day: Tuesday");
        assertEquals(at(2026, 10, 13, 8, 0), PrismBusinessCalendar.nextOpening(at(2026, 10, 12, 9, 0)), "on the holiday itself: the next business day");
    }

    // ------------------------------------------------------------ the order deadline examples

    @Test
    void mondayTenAmIsDueTuesdaySixPm() {
        assertEquals(at(2026, 10, 6, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 5, 10, 0)));
    }

    @Test
    void thursdayFourPmIsDueFridaySixPm() {
        assertEquals(at(2026, 10, 9, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 8, 16, 0)));
    }

    @Test
    void fridayThreePmIsDueMondaySixPm() {
        assertEquals(at(2026, 10, 19, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 16, 15, 0)));
    }

    @Test
    void fridaySevenPmBecomesEligibleMondayAndIsDueTuesdaySixPm() {
        assertEquals(at(2026, 10, 20, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 16, 19, 0)));
    }

    @Test
    void saturdayIsDueTuesdaySixPm() {
        assertEquals(at(2026, 10, 20, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 17, 12, 0)));
        assertEquals(at(2026, 10, 20, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 18, 12, 0)), "and Sunday");
    }

    @Test
    void aRequestBeforeOpeningBecomesEligibleAtOpeningThatSameDay() {
        assertEquals(at(2026, 10, 14, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 13, 6, 0)),
                "Tuesday 6 AM is eligible Tuesday 8 AM and due the next business day");
    }

    @Test
    void aRequestAtExactlySixPmIsAfterHours() {
        assertEquals(at(2026, 10, 15, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 10, 13, 18, 0)),
                "Tuesday 6:00 PM is eligible Wednesday 8 AM and due Thursday 6 PM");
    }

    @Test
    void aHolidayInTheMiddleIsSkipped() {
        // Wednesday before Thanksgiving: Thursday is a holiday, so the next business day is Friday
        assertEquals(at(2026, 11, 27, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 11, 25, 16, 0)));
        // Thursday 24 December 2026: Friday is Christmas, then a weekend
        assertEquals(at(2026, 12, 28, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2026, 12, 24, 10, 0)));
        // Wednesday 31 December 2025: Thursday 1 January is a holiday
        assertEquals(at(2026, 1, 2, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2025, 12, 31, 10, 0)));
    }

    @Test
    void aHolidayObservedAcrossTheYearBoundaryIsSkipped() {
        // 1 January 2028 is a Saturday, observed on Friday 31 December 2027
        assertEquals(at(2028, 1, 3, 18, 0), PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2027, 12, 30, 11, 0)),
                "the next business day after Thursday 30 December 2027 is Monday 3 January");
    }

    // ------------------------------------------------------------ operating hours between and after

    @Test
    void thirtyOperatingHoursFromMondayOpeningEndOnWednesdayAtClosing() {
        assertEquals(at(2026, 10, 21, 18, 0), PrismBusinessCalendar.plus(at(2026, 10, 19, 8, 0), PrismBusinessCalendar.CASE_TURNAROUND));
    }

    @Test
    void thirtyOperatingHoursFromMondayNoonEndOnThursdayNoon() {
        assertEquals(at(2026, 10, 22, 12, 0), PrismBusinessCalendar.plus(at(2026, 10, 19, 12, 0), PrismBusinessCalendar.CASE_TURNAROUND));
    }

    @Test
    void theClockStartsAtTheNextOpeningWhenTheStartIsAfterHours() {
        assertEquals(at(2026, 10, 19, 9, 0), PrismBusinessCalendar.plus(at(2026, 10, 17, 12, 0), Duration.ofHours(1)), "Saturday noon + 1 h");
        assertEquals(at(2026, 10, 19, 9, 0), PrismBusinessCalendar.plus(at(2026, 10, 16, 20, 0), Duration.ofHours(1)), "Friday 8 PM + 1 h");
    }

    @Test
    void weekendsAndHolidaysAddNoOperatingTime() {
        // Friday 4 PM to Tuesday 9 AM across Columbus Day (Monday 12 October 2026): 2 h Friday + 1 h Tuesday
        assertEquals(Duration.ofHours(3), PrismBusinessCalendar.between(at(2026, 10, 9, 16, 0), at(2026, 10, 13, 9, 0)));
        assertEquals(Duration.ZERO, PrismBusinessCalendar.between(at(2026, 10, 10, 0, 0), at(2026, 10, 12, 23, 0)), "weekend and holiday only");
        assertEquals(Duration.ZERO, PrismBusinessCalendar.between(at(2026, 10, 14, 12, 0), at(2026, 10, 14, 12, 0)));
        assertEquals(Duration.ZERO, PrismBusinessCalendar.between(at(2026, 10, 14, 12, 0), at(2026, 10, 14, 11, 0)), "backwards");
    }

    // ------------------------------------------------------------ daylight saving time

    @Test
    void thirtyOperatingHoursAcrossTheSpringClockChangeAreStillThirtyOperatingHours() {
        // clocks go forward on Sunday 14 March 2027; Friday 12 March 2 PM + 30 operating hours
        Instant end = PrismBusinessCalendar.plus(at(2027, 3, 12, 14, 0), PrismBusinessCalendar.CASE_TURNAROUND);

        assertEquals(at(2027, 3, 17, 14, 0), end, "Fri 4 h, Mon 10 h, Tue 10 h, Wed 6 h");
        assertEquals(Duration.ofHours(30), PrismBusinessCalendar.between(at(2027, 3, 12, 14, 0), end));
    }

    @Test
    void aWeekendCrossingTheSpringClockChangeLosesNoOperatingTime() {
        assertEquals(Duration.ofHours(20), PrismBusinessCalendar.between(at(2027, 3, 12, 8, 0), at(2027, 3, 15, 18, 0)), "Friday and Monday, 10 h each");
        assertEquals(Duration.ofHours(10), PrismBusinessCalendar.between(at(2027, 3, 15, 8, 0), at(2027, 3, 15, 18, 0)),
                "Monday 15 March is on summer time: its 8-18 window is still ten hours");
    }

    @Test
    void thirtyOperatingHoursAcrossTheAutumnClockChangeAreStillThirtyOperatingHours() {
        // clocks go back on Sunday 7 November 2027; Friday 5 November 2 PM + 30 operating hours
        Instant end = PrismBusinessCalendar.plus(at(2027, 11, 5, 14, 0), PrismBusinessCalendar.CASE_TURNAROUND);

        assertEquals(at(2027, 11, 10, 14, 0), end);
        assertEquals(Duration.ofHours(30), PrismBusinessCalendar.between(at(2027, 11, 5, 14, 0), end));
    }

    @Test
    void theDeadlineStaysAtSixPmLocalTimeOnEitherSideOfAClockChange() {
        Instant beforeChange = PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2027, 3, 11, 10, 0)); // Friday 12 March
        Instant afterChange = PrismBusinessCalendar.dueByEndOfNextBusinessDay(at(2027, 3, 15, 10, 0)); // Tuesday 16 March

        assertEquals(18, beforeChange.atZone(PrismBusinessCalendar.ZONE).getHour());
        assertEquals(18, afterChange.atZone(PrismBusinessCalendar.ZONE).getHour());
        assertEquals(Duration.ofHours(24 * 4 - 1), Duration.between(beforeChange, afterChange), "four calendar days, one hour fewer in real time");
    }

    // ------------------------------------------------------------ windows

    @Test
    void windowsAreTheOperatingStretchesInTheSpanClippedToIt() {
        List<Window> windows = PrismBusinessCalendar.windows(at(2026, 10, 16, 16, 0), at(2026, 10, 20, 9, 0));

        assertEquals(List.of(
                new Window(at(2026, 10, 16, 16, 0), at(2026, 10, 16, 18, 0)),
                new Window(at(2026, 10, 19, 8, 0), at(2026, 10, 19, 18, 0)),
                new Window(at(2026, 10, 20, 8, 0), at(2026, 10, 20, 9, 0))), windows);
    }

    @Test
    void windowsOfASpanThatIsEmptyOrBackwardsAreEmpty() {
        assertTrue(PrismBusinessCalendar.windows(at(2026, 10, 14, 12, 0), at(2026, 10, 14, 12, 0)).isEmpty());
        assertTrue(PrismBusinessCalendar.windows(at(2026, 10, 14, 12, 0), at(2026, 10, 14, 11, 0)).isEmpty());
        assertTrue(PrismBusinessCalendar.windows(at(2026, 10, 17, 0, 0), at(2026, 10, 18, 23, 0)).isEmpty(), "a weekend");
    }

    @Test
    void theWindowsAddUpToTheOperatingTimeBetween() {
        Instant from = at(2026, 10, 14, 13, 30);
        Instant to = at(2026, 10, 28, 9, 15);
        Duration sum = PrismBusinessCalendar.windows(from, to).stream().map(Window::length).reduce(Duration.ZERO, Duration::plus);

        assertEquals(PrismBusinessCalendar.between(from, to), sum);
    }

    @Test
    void theNextBusinessDaySkipsWeekendsAndHolidays() {
        assertEquals(LocalDate.of(2026, 10, 15), PrismBusinessCalendar.nextBusinessDayAfter(LocalDate.of(2026, 10, 14)));
        assertEquals(LocalDate.of(2026, 10, 19), PrismBusinessCalendar.nextBusinessDayAfter(LocalDate.of(2026, 10, 16)));
        assertEquals(LocalDate.of(2026, 10, 13), PrismBusinessCalendar.nextBusinessDayAfter(LocalDate.of(2026, 10, 9)), "Monday 12 October is Columbus Day");
    }
}
