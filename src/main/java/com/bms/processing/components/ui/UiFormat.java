package com.bms.processing.components.ui;

import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/** Display helpers shared by the Phase 2 screens. Times are stored as instants and shown in the server's zone. */
public final class UiFormat {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");

    private UiFormat() {
    }

    public static String dateTime(Instant instant) {
        return instant == null ? "" : DATE_TIME.format(instant.atZone(ZoneId.systemDefault()));
    }

    public static String date(LocalDate date) {
        return date == null ? "" : DATE.format(date);
    }

    /** "5 min ago", "3 h ago", "2 d ago"; empty for null. */
    public static String ago(Instant instant, Instant now) {
        if (instant == null) {
            return "never";
        }

        Duration d = Duration.between(instant, now);

        if (d.isNegative()) {
            return "just now";
        }

        if (d.toMinutes() < 1) {
            return "just now";
        }

        if (d.toHours() < 1) {
            return d.toMinutes() + " min ago";
        }

        if (d.toDays() < 1) {
            return d.toHours() + " h ago";
        }

        return d.toDays() + " d ago";
    }

    /** "2 d 3 h", "45 min", "3 h 20 min"; a dash for null. */
    public static String duration(Duration duration) {
        if (duration == null) {
            return "—";
        }

        long minutes = duration.toMinutes();

        if (minutes < 1) {
            return duration.toSeconds() + " s";
        }

        if (minutes < 60) {
            return minutes + " min";
        }

        long hours = minutes / 60;

        if (hours < 48) {
            return hours + " h" + (minutes % 60 == 0 ? "" : " " + (minutes % 60) + " min");
        }

        return (hours / 24) + " d" + (hours % 24 == 0 ? "" : " " + (hours % 24) + " h");
    }

    public static String orDash(Object value) {
        return value == null || value.toString().isBlank() ? "—" : value.toString();
    }

    public static void success(String message) {
        Notification.show(message, 3500, Notification.Position.MIDDLE).addThemeVariants(NotificationVariant.LUMO_SUCCESS);
    }

    public static void error(String message) {
        Notification.show(message, 6000, Notification.Position.MIDDLE).addThemeVariants(NotificationVariant.LUMO_ERROR);
    }
}
