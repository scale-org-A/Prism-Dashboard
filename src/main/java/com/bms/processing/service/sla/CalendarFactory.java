package com.bms.processing.service.sla;

import com.bms.processing.entity.BusinessCalendarEntity;
import com.bms.processing.entity.BusinessCalendarHolidayEntity;
import com.bms.processing.service.sla.BusinessTime.Calendar;

import java.time.DateTimeException;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Turns stored calendar settings into the pure {@link Calendar}, and validates them. */
public final class CalendarFactory {

    private CalendarFactory() {
    }

    public static Calendar toCalendar(BusinessCalendarEntity entity, Collection<BusinessCalendarHolidayEntity> holidays) {
        Set<LocalDate> days = new HashSet<>();

        for (BusinessCalendarHolidayEntity h : holidays) {
            days.add(h.getHolidayDate());
        }

        return new Calendar(ZoneId.of(entity.getTimeZone()), parseDays(entity.getWorkDays()), entity.getDayStart(), entity.getDayEnd(), days);
    }

    /** Parses {@code MON,TUE,...}; unknown tokens are ignored (validation reports them). */
    public static Set<DayOfWeek> parseDays(String csv) {
        Set<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);

        if (csv == null) {
            return days;
        }

        for (String token : csv.split(",")) {
            String t = token.trim().toUpperCase(Locale.ROOT);

            for (DayOfWeek d : DayOfWeek.values()) {
                if (d.name().startsWith(t) && t.length() >= 3) {
                    days.add(d);
                }
            }
        }

        return days;
    }

    public static List<String> problems(BusinessCalendarEntity c) {
        List<String> problems = new ArrayList<>();

        if (c.getName() == null || c.getName().isBlank()) {
            problems.add("A name is required.");
        }

        try {
            ZoneId.of(c.getTimeZone());
        } catch (DateTimeException | NullPointerException ex) {
            problems.add("The time zone must be an IANA zone such as America/Chicago.");
        }

        String csv = c.getWorkDays() == null ? "" : c.getWorkDays();

        for (String token : csv.split(",")) {
            String t = token.trim().toUpperCase(Locale.ROOT);

            if (!t.isEmpty() && parseDays(t).isEmpty()) {
                problems.add("'" + token.trim() + "' is not a day (use MON,TUE,WED,THU,FRI,SAT,SUN).");
            }
        }

        if (parseDays(csv).isEmpty()) {
            problems.add("At least one working day is required.");
        }

        if (c.getDayStart() == null || c.getDayEnd() == null || !c.getDayStart().isBefore(c.getDayEnd())) {
            problems.add("The working day must end after it starts.");
        }

        return problems;
    }
}
