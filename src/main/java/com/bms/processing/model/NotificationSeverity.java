package com.bms.processing.model;

import java.util.Locale;

/**
 * How urgently a notification asks for attention. The order is the order of importance, so {@link #atLeast} means "as important or more".
 *
 * <ul>
 *   <li>{@link #CRITICAL}: a confirmed major operational incident that needs immediate attention (a major PACS outage, widespread
 *       transfer disruption). Nothing routine is ever critical.</li>
 *   <li>{@link #HIGH}: a time-sensitive operational exception: overdue processing, an overdue order, a significant vendor failure, an
 *       urgent unresolved issue.</li>
 *   <li>{@link #NORMAL}: a routine event somebody should act on: a new CD or links order, an incoming study, a new intake candidate, a
 *       case ready for review.</li>
 *   <li>{@link #INFO}: something to know, nothing to do: a case was completed, an order was delivered, an issue was resolved, an
 *       assignment changed.</li>
 * </ul>
 *
 * 10202026 This replaces INFO / WARNING / CRITICAL. Task priority is a different thing and never decides severity. Rows written
 * before this change may still say WARNING; they are read as {@link #HIGH} (the nearest level, the stored text is left as it was),
 * see {@link #fromStored}.
 */
public enum NotificationSeverity {
    INFO("Info"),
    NORMAL("Normal"),
    HIGH("High"),
    CRITICAL("Critical");

    private final String label;

    NotificationSeverity(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    public boolean atLeast(NotificationSeverity other) {
        return ordinal() >= other.ordinal();
    }

    /** What the database holds, including the pre-10202026 word WARNING, which meant what HIGH means now. Unknown text reads as NORMAL. */
    public static NotificationSeverity fromStored(String stored) {
        if (stored == null) {
            return null;
        }

        String value = stored.trim().toUpperCase(Locale.ROOT);

        if (value.equals("WARNING")) {
            return HIGH;
        }

        for (NotificationSeverity severity : values()) {
            if (severity.name().equals(value)) {
                return severity;
            }
        }

        return NORMAL;
    }
}
