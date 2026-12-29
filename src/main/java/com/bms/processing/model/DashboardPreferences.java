package com.bms.processing.model;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Per-user Summary dashboard settings. Purely presentational: hiding or reordering a widget never
 * changes what data a user is allowed to see, and nothing here carries permissions.
 *
 * Instances are always passed through {@link #sanitized()} when read from storage or received from the
 * UI, so unknown, duplicate or missing values can never break the page.
 */
public record DashboardPreferences(
        int version,
        LowerLayout lowerLayout,
        List<Widget> lowerOrder,
        Set<Widget> hidden
) {

    public static final int CURRENT_VERSION = 1;

    /** Widgets the live Summary page draws. */
    public enum Widget {
        NEEDS_ATTENTION("Needs Attention", true),
        PROCESSING("Processing", true),
        RECENT_ACTIVITY("Recent Activity", true),
        UPCOMING("Upcoming", false),
        ERRORS("Errors", false),
        PROCESSED("Processed", false),
        COMPLETED("Completed (Last 30 Days)", false);

        private final String label;
        private final boolean top;

        Widget(String label, boolean top) {
            this.label = label;
            this.top = top;
        }

        public String label() {
            return label;
        }

        /** Top widgets share the first row; the others form the orderable lower section. */
        public boolean isTop() {
            return top;
        }
    }

    public enum LowerLayout {
        /** One widget per row (the original layout). */
        STACKED,
        /** Two widgets per row. */
        TWO_COLUMN
    }

    /** Lower widgets in their default order. */
    public static List<Widget> defaultLowerOrder() {
        return List.of(Widget.UPCOMING, Widget.ERRORS, Widget.PROCESSED, Widget.COMPLETED);
    }

    public static DashboardPreferences defaults() {
        return new DashboardPreferences(CURRENT_VERSION, LowerLayout.STACKED, defaultLowerOrder(), Set.of());
    }

    /** A copy that is always valid: known values only, every lower widget exactly once. */
    public DashboardPreferences sanitized() {
        LowerLayout layout = lowerLayout == null ? LowerLayout.STACKED : lowerLayout;

        List<Widget> order = new ArrayList<>();

        if (lowerOrder != null) {
            for (Widget widget : lowerOrder) {
                if (widget != null && !widget.isTop() && !order.contains(widget)) {
                    order.add(widget);
                }
            }
        }

        for (Widget widget : defaultLowerOrder()) {
            if (!order.contains(widget)) {
                order.add(widget);
            }
        }

        Set<Widget> hiddenWidgets = new LinkedHashSet<>();

        if (hidden != null) {
            for (Widget widget : hidden) {
                if (widget != null) {
                    hiddenWidgets.add(widget);
                }
            }
        }

        return new DashboardPreferences(
                CURRENT_VERSION,
                layout,
                List.copyOf(order),
                hiddenWidgets.isEmpty() ? Set.of() : Set.copyOf(EnumSet.copyOf(hiddenWidgets))
        );
    }

    public boolean isVisible(Widget widget) {
        return hidden == null || !hidden.contains(widget);
    }

    /** Value equality that ignores the order of the hidden set. */
    public boolean sameAs(DashboardPreferences other) {
        if (other == null) {
            return false;
        }

        DashboardPreferences a = sanitized();
        DashboardPreferences b = other.sanitized();

        return a.lowerLayout() == b.lowerLayout()
                && a.lowerOrder().equals(b.lowerOrder())
                && a.hidden().equals(b.hidden());
    }
}
