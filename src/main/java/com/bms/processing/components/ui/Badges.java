package com.bms.processing.components.ui;

import com.vaadin.flow.component.html.Span;

/**
 * Status badges built on Lumo's {@code badge} theme so every screen shows the same states the same way, and the
 * look can change in one place (the theme) without touching the views.
 */
public final class Badges {

    public enum Tone {
        NEUTRAL(""),
        SUCCESS("success"),
        WARNING("warning"),
        ERROR("error"),
        INFO("contrast");

        private final String theme;

        Tone(String theme) {
            this.theme = theme;
        }
    }

    private Badges() {
    }

    public static Span of(String text, Tone tone) {
        Span badge = new Span(text);

        badge.getElement().getThemeList().add("badge");

        if (!tone.theme.isEmpty()) {
            badge.getElement().getThemeList().add(tone.theme);
        }

        return badge;
    }

    public static Span of(String text, Tone tone, String tooltip) {
        Span badge = of(text, tone);

        if (tooltip != null && !tooltip.isBlank()) {
            badge.getElement().setAttribute("title", tooltip);
        }

        return badge;
    }

    /**
     * 10202026 The one badge for a notification's severity, used by the bell, the Notifications page and Alerts: the same word, tone and
     * icon everywhere (the icon, and the word, so the level is not carried by colour alone). {@code data-severity} is for tests and styling.
     */
    public static Span severity(com.bms.processing.model.NotificationSeverity severity) {
        Tone tone = switch (severity) {
            case CRITICAL -> Tone.ERROR;
            case HIGH -> Tone.WARNING;
            case NORMAL -> Tone.NEUTRAL;
            case INFO -> Tone.INFO;
        };
        com.vaadin.flow.component.icon.VaadinIcon glyph = switch (severity) {
            case CRITICAL -> com.vaadin.flow.component.icon.VaadinIcon.EXCLAMATION_CIRCLE;
            case HIGH -> com.vaadin.flow.component.icon.VaadinIcon.WARNING;
            case NORMAL -> com.vaadin.flow.component.icon.VaadinIcon.CIRCLE_THIN;
            case INFO -> com.vaadin.flow.component.icon.VaadinIcon.INFO_CIRCLE_O;
        };

        Span badge = of("", tone);
        com.vaadin.flow.component.icon.Icon icon = glyph.create();
        icon.getStyle().set("width", "0.9em").set("height", "0.9em").set("margin-right", "0.25em");
        icon.getElement().setAttribute("aria-hidden", "true");
        badge.add(icon, new Span(severity.label()));
        badge.getElement().setAttribute("data-severity", severity.name());
        badge.addClassName("severity-badge");

        return badge;
    }
}
