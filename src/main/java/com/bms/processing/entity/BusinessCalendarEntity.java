package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.LocalTime;

/** Working hours used by business-time SLA targets. Holidays are separate rows. */
@Entity
@Table(name = "business_calendar")
public class BusinessCalendarEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String name;

    /** IANA zone id such as {@code America/Chicago}. Working hours are read in this zone. */
    @Column(name = "time_zone", nullable = false, length = 60)
    private String timeZone = "America/Chicago";

    /** Comma separated three-letter day codes, for example {@code MON,TUE,WED,THU,FRI}. */
    @Column(name = "work_days", nullable = false, length = 40)
    private String workDays = "MON,TUE,WED,THU,FRI";

    @Column(name = "day_start", nullable = false)
    private LocalTime dayStart = LocalTime.of(8, 0);

    @Column(name = "day_end", nullable = false)
    private LocalTime dayEnd = LocalTime.of(17, 0);

    @Column(nullable = false)
    private boolean active = true;

    public Long getId() {
        return id;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getTimeZone() {
        return timeZone;
    }

    public void setTimeZone(String timeZone) {
        this.timeZone = timeZone;
    }

    public String getWorkDays() {
        return workDays;
    }

    public void setWorkDays(String workDays) {
        this.workDays = workDays;
    }

    public LocalTime getDayStart() {
        return dayStart;
    }

    public void setDayStart(LocalTime dayStart) {
        this.dayStart = dayStart;
    }

    public LocalTime getDayEnd() {
        return dayEnd;
    }

    public void setDayEnd(LocalTime dayEnd) {
        this.dayEnd = dayEnd;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }
}
