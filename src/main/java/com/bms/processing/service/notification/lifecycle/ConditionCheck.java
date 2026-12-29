package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.ResolutionReason;

import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Knows when the condition behind one family of notifications has ended. Given active notifications of its categories it
 * returns the ones that no longer apply, with the reason. A notification whose condition cannot be judged (data missing, the
 * key not understood) is simply not returned: it stays active, because an alert is never closed on a guess.
 *
 * Checks read the real state (case status, issue, order ...), never the notification text. They do not change anything;
 * {@link NotificationResolver} does.
 */
public interface ConditionCheck {

    /** The categories this check judges. */
    Set<NotificationCategory> categories();

    /** The ids (with reasons) of those {@code active} notifications whose condition has ended. */
    Map<Long, ResolutionReason> ended(List<NotificationEntity> active);

    /** The number at position {@code part} of a dedupe key such as {@code ORDER:12:READY_FOR_BMS}, or null when it is not a number. */
    static Long idAt(NotificationEntity n, int part) {
        String key = n.getDedupeKey();

        if (key == null) {
            return null;
        }

        String[] parts = key.split(":");

        if (parts.length <= part) {
            return null;
        }

        try {
            return Long.valueOf(parts[part]);
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** The text at position {@code part} of a dedupe key, or null. */
    static String textAt(NotificationEntity n, int part) {
        String key = n.getDedupeKey();

        if (key == null) {
            return null;
        }

        String[] parts = key.split(":");

        return parts.length <= part ? null : parts[part];
    }
}
