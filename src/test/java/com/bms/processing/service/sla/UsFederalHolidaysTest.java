package com.bms.processing.service.sla;

import com.bms.processing.service.sla.UsFederalHolidays.Holiday;
import org.junit.jupiter.api.Test;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The federal holiday rules, checked against known calendar dates. */
class UsFederalHolidaysTest {

    private static LocalDate observedOf(int year, String name) {
        return UsFederalHolidays.forYear(year).stream().filter(h -> h.name().startsWith(name)).findFirst().orElseThrow().observed();
    }

    @Test
    void theMovableHolidaysFallOnTheRightWeekdayOfTheMonth() {
        assertEquals(LocalDate.of(2026, 1, 19), observedOf(2026, "Birthday of Martin Luther King"));
        assertEquals(LocalDate.of(2026, 2, 16), observedOf(2026, "Washington"));
        assertEquals(LocalDate.of(2026, 5, 25), observedOf(2026, "Memorial"));
        assertEquals(LocalDate.of(2026, 9, 7), observedOf(2026, "Labor"));
        assertEquals(LocalDate.of(2026, 10, 12), observedOf(2026, "Columbus"));
        assertEquals(LocalDate.of(2026, 11, 26), observedOf(2026, "Thanksgiving"));

        assertEquals(LocalDate.of(2025, 5, 26), observedOf(2025, "Memorial"), "the LAST Monday of May");
        assertEquals(LocalDate.of(2024, 5, 27), observedOf(2024, "Memorial"));
        assertEquals(LocalDate.of(2025, 11, 27), observedOf(2025, "Thanksgiving"), "the fourth Thursday, not the last");
        assertEquals(LocalDate.of(2020, 11, 26), observedOf(2020, "Thanksgiving"));
    }

    @Test
    void aFixedHolidayOnASaturdayIsObservedTheFridayBefore() {
        assertEquals(LocalDate.of(2026, 7, 3), observedOf(2026, "Independence"), "4 July 2026 is a Saturday");
        assertEquals(LocalDate.of(2027, 12, 24), observedOf(2027, "Christmas"), "25 December 2027 is a Saturday");
        assertEquals(LocalDate.of(2027, 6, 18), observedOf(2027, "Juneteenth"), "19 June 2027 is a Saturday");
    }

    @Test
    void aFixedHolidayOnASundayIsObservedTheMondayAfter() {
        assertEquals(LocalDate.of(2027, 7, 5), observedOf(2027, "Independence"), "4 July 2027 is a Sunday");
        assertEquals(LocalDate.of(2021, 11, 11), observedOf(2021, "Veterans"), "11 November 2021 is a Thursday: unchanged");
        assertEquals(LocalDate.of(2023, 11, 10), observedOf(2023, "Veterans"), "11 November 2023 is a Saturday");
        assertEquals(LocalDate.of(2022, 12, 26), observedOf(2022, "Christmas"), "25 December 2022 is a Sunday");
    }

    @Test
    void aFixedHolidayOnAWeekdayIsNotMoved() {
        assertEquals(LocalDate.of(2026, 1, 1), observedOf(2026, "New Year"));
        assertEquals(LocalDate.of(2026, 12, 25), observedOf(2026, "Christmas"));
        assertEquals(LocalDate.of(2026, 6, 19), observedOf(2026, "Juneteenth"));
        assertEquals(LocalDate.of(2026, 11, 11), observedOf(2026, "Veterans"));
    }

    @Test
    void newYearsDayOnASaturdayIsObservedOn31DecemberOfTheYearBefore() {
        // 1 January 2028 is a Saturday
        assertEquals(DayOfWeek.SATURDAY, LocalDate.of(2028, 1, 1).getDayOfWeek());
        assertEquals(LocalDate.of(2027, 12, 31), observedOf(2028, "New Year"));
        assertTrue(UsFederalHolidays.observedDates(2028, 2028).contains(LocalDate.of(2027, 12, 31)),
                "asking for 2028 also finds the day observed in 2027");
        assertTrue(UsFederalHolidays.observedDates(2027, 2027).contains(LocalDate.of(2027, 12, 31)),
                "asking only for 2027 must include 31 December, which is New Year's Day of 2028 observed");
        assertTrue(UsFederalHolidays.isObserved(LocalDate.of(2027, 12, 31)), "and a date in 2027 knows it is a holiday of 2028");
        assertEquals(LocalDate.of(2021, 12, 31), observedOf(2022, "New Year"), "1 January 2022 was a Saturday too");
    }

    @Test
    void newYearsDayOnASundayIsObservedOn2January() {
        assertEquals(DayOfWeek.SUNDAY, LocalDate.of(2023, 1, 1).getDayOfWeek());
        assertEquals(LocalDate.of(2023, 1, 2), observedOf(2023, "New Year"));
    }

    @Test
    void juneteenthStartsIn2021() {
        assertFalse(UsFederalHolidays.forYear(2020).stream().anyMatch(h -> h.name().startsWith("Juneteenth")));
        assertTrue(UsFederalHolidays.forYear(2021).stream().anyMatch(h -> h.name().startsWith("Juneteenth")));
        assertEquals(10, UsFederalHolidays.forYear(2020).size());
        assertEquals(11, UsFederalHolidays.forYear(2026).size());
    }

    @Test
    void anObservedDateIsNeverAWeekendDay() {
        for (int year = 2000; year <= 2100; year++) {
            for (Holiday h : UsFederalHolidays.forYear(year)) {
                DayOfWeek day = h.observed().getDayOfWeek();

                assertTrue(day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY, h.name() + " " + year + " observed on " + day);
            }
        }
    }

    @Test
    void aSpanOfYearsCoversEveryHolidayOfEachYear() {
        Set<LocalDate> dates = UsFederalHolidays.observedDates(2026, 2027);
        List<LocalDate> expected = List.of(LocalDate.of(2026, 1, 1), LocalDate.of(2026, 7, 3), LocalDate.of(2026, 12, 25),
                LocalDate.of(2027, 1, 1), LocalDate.of(2027, 7, 5), LocalDate.of(2027, 12, 24));

        assertTrue(dates.containsAll(expected));
    }

    @Test
    void anOrdinaryDayIsNotAHoliday() {
        assertFalse(UsFederalHolidays.isObserved(LocalDate.of(2026, 10, 14)));
        assertFalse(UsFederalHolidays.isObserved(LocalDate.of(2026, 7, 4)), "the Saturday itself is not the observed day");
    }
}
