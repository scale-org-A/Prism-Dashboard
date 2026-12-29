package com.bms.processing.components;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;

/**
 * A Summary panel with a fixed height (10182026 Phase 2.1 refinement): the title stays put, the body scrolls inside the
 * card, and an empty panel keeps the same size and shows a short message. All sizing lives in the theme
 * ({@code .prism-panel}, {@code --prism-panel-height-*}); nothing here sets a height inline.
 */
public class DashboardWidget extends Div {

    /** The two heights the Summary uses: the three top panels and the four workflow panels below them. */
    public enum Size {
        PRIMARY("prism-panel--primary"),
        LOWER("prism-panel--lower");

        private final String cssClass;

        Size(String cssClass) {
            this.cssClass = cssClass;
        }
    }

    public DashboardWidget(String title, Component content) {
        this(title, content, Size.LOWER, null);
    }

    public DashboardWidget(String title, Component content, Size size) {
        this(title, content, size, null);
    }

    /**
     * @param emptyMessage when not null the panel is empty: the message is shown instead of the content, at the same size
     */
    public DashboardWidget(String title, Component content, Size size, String emptyMessage) {
        addClassNames("prism-panel", size.cssClass);
        getElement().setAttribute("data-panel", title);

        H3 header = new H3(title);
        header.addClassName("prism-panel__title");

        Div body = new Div();
        body.addClassName("prism-panel__body");

        if (emptyMessage != null) {
            getElement().setAttribute("data-empty", "true");

            Span empty = new Span(emptyMessage);
            empty.addClassName("prism-panel__empty");
            empty.getElement().setAttribute("role", "status");
            body.add(empty);
        } else {
            body.add(content);
        }

        add(header, body);
    }
}
