package com.bms.processing.model;

/** The clock an SLA target is measured on. */
public enum ClockMode {
    /** Wall-clock time, nights and weekends included. */
    CALENDAR,
    /** Only the working hours of a business calendar count. */
    BUSINESS
}
