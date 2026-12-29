package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.model.NotificationSeverity;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;

/**
 * 10202026 What an in-app notification will look like where people read it: as a row of the bell list and as a row of the Notifications
 * page, built from the same pieces (the severity badge, a bold unread title, a muted message). It is a picture of the real thing, made of text
 * nodes, so nothing typed into a title or message can inject markup. Built from sample data; no real patient is ever shown.
 */
public class InAppPreview extends Div {

    public InAppPreview(String title, String message, NotificationSeverity severity) {
        addClassName("inapp-preview");
        setId("nc-inapp-preview");
        getElement().setAttribute("aria-label", "Preview of the notification");

        add(label("In the bell"), bell(title, message, severity), label("On the Notifications page"), page(title, message, severity));
    }

    private static Span label(String text) {
        Span label = new Span(text);
        label.addClassName("inapp-preview__label");

        return label;
    }

    private static Div bell(String title, String message, NotificationSeverity severity) {
        Span heading = new Span(title);
        heading.addClassName("inapp-preview__title");

        Div top = new Div(Badges.severity(severity), heading);
        top.addClassName("inapp-preview__top");

        Span meta = new Span("just now");
        meta.addClassName("inapp-preview__meta");

        Div row = new Div(top, messageLine(message), meta);
        row.addClassName("inapp-preview__bell");
        row.setId("nc-inapp-preview-bell");

        return row;
    }

    private static Div page(String title, String message, NotificationSeverity severity) {
        Span heading = new Span(title);
        heading.addClassName("inapp-preview__title");

        Div text = new Div(heading, messageLine(message));
        text.addClassName("inapp-preview__text");

        Span unread = Badges.of("Unread", Badges.Tone.INFO);

        Div row = new Div(text, Badges.severity(severity), unread);
        row.addClassName("inapp-preview__page");
        row.setId("nc-inapp-preview-page");

        return row;
    }

    private static Div messageLine(String message) {
        Div line = new Div();
        line.addClassName("inapp-preview__message");
        line.setText(message == null ? "" : message);

        return line;
    }
}
