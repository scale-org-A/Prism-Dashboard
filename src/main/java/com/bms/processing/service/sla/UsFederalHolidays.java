package com.bms.processing.service.sla;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.Month;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * The standard US federal holidays (5 U.S.C. 6103) with the days they are OBSERVED, computed from the rules rather than
 * typed in: a holiday on a Saturday is observed the Friday before, one on a Sunday the Monday after. That can move a date
 * into the neighbouring year (New Year's Day on a Saturday is observed on 31 December of the year before), so the observed
 * dates of a span of years are taken from the holidays of the year before and after it as well.
 *
 * Pure and deterministic: no clock, no I/O. Inauguration Day, which applies only in one region, is not included.
 */
public final class UsFederalHolidays {

    /** A holiday: the date it falls on, the weekday it is observed on, and its name. */
    public record Holiday(String name, LocalDate actual, LocalDate observed) {
    }

    /** Juneteenth became a federal holiday in 2021. */
    static final int JUNETEENTH_FROM = 2021;

    private UsFederalHolidays() {
    }

    /** The holidays that fall in {@code year} (their observed dates may be in the previous or next year). */
    public static List<Holiday> forYear(int year) {
        List<Holiday> holidays = new ArrayList<>();

        holidays.add(fixed("New Year's Day", LocalDate.of(year, Month.JANUARY, 1)));
        holidays.add(nth("Birthday of Martin Luther King, Jr.", year, Month.JANUARY, DayOfWeek.MONDAY, 3));
        holidays.add(nth("Washington's Birthday", year, Month.FEBRUARY, DayOfWeek.MONDAY, 3));
        holidays.add(last("Memorial Day", year, Month.MAY, DayOfWeek.MONDAY));

        if (year >= JUNETEENTH_FROM) {
            holidays.add(fixed("Juneteenth National Independence Day", LocalDate.of(year, Month.JUNE, 19)));
        }

        holidays.add(fixed("Independence Day", LocalDate.of(year, Month.JULY, 4)));
        holidays.add(nth("Labor Day", year, Month.SEPTEMBER, DayOfWeek.MONDAY, 1));
        holidays.add(nth("Columbus Day", year, Month.OCTOBER, DayOfWeek.MONDAY, 2));
        holidays.add(fixed("Veterans Day", LocalDate.of(year, Month.NOVEMBER, 11)));
        holidays.add(nth("Thanksgiving Day", year, Month.NOVEMBER, DayOfWeek.THURSDAY, 4));
        holidays.add(fixed("Christmas Day", LocalDate.of(year, Month.DECEMBER, 25)));

        return holidays;
    }

    /**
     * Every observed date of the holidays of the years {@code from} to {@code to + 1}. The next year is included because its
     * New Year's Day can be observed on 31 December of {@code to}; no holiday is ever observed in the following year.
     */
    public static Set<LocalDate> observedDates(int from, int to) {
        Set<LocalDate> dates = new LinkedHashSet<>();

        for (int year = from; year <= to + 1; year++) {
            forYear(year).forEach(h -> dates.add(h.observed()));
        }

        return dates;
    }

    /** True when {@code date} is the observed day of a federal holiday. */
    public static boolean isObserved(LocalDate date) {
        return forYear(date.getYear()).stream().anyMatch(h -> h.observed().equals(date))
                || forYear(date.getYear() + 1).stream().anyMatch(h -> h.observed().equals(date));
    }

    // ------------------------------------------------------------------ rules

    private static Holiday fixed(String name, LocalDate actual) {
        return new Holiday(name, actual, observed(actual));
    }

    private static Holiday nth(String name, int year, Month month, DayOfWeek day, int n) {
        LocalDate actual = LocalDate.of(year, month, 1).with(TemporalAdjusters.dayOfWeekInMonth(n, day));

        return new Holiday(name, actual, actual); // a Monday or Thursday holiday is never moved
    }

    private static Holiday last(String name, int year, Month month, DayOfWeek day) {
        LocalDate actual = LocalDate.of(year, month, 1).with(TemporalAdjusters.lastInMonth(day));

        return new Holiday(name, actual, actual);
    }

    /** Saturday is observed on the Friday before, Sunday on the Monday after. */
    static LocalDate observed(LocalDate actual) {
        return switch (actual.getDayOfWeek()) {
            case SATURDAY -> actual.minusDays(1);
            case SUNDAY -> actual.plusDays(1);
            default -> actual;
        };
    }
}
