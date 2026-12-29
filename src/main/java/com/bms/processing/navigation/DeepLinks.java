package com.bms.processing.navigation;

import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.TaskSource;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 10202026 The one table that says where a notification or a task leads. Pure (no Spring, no UI, no database), so every rule is a
 * plain unit test. It reads only the ids stored with the item; a missing id falls back to the id inside the item's own key
 * ({@code ORDER:12:CREATED}, {@code ISSUE:7}, {@code order:12:fulfil}), which is how items created before the ids were stored are
 * still found. Whether the target still exists and may be seen is decided later, by {@link DeepLinkNavigator}.
 */
public final class DeepLinks {

    private static final Pattern ORDER_KEY = Pattern.compile("^ORDER(?:DL)?:(\\d+):");
    private static final Pattern ISSUE_KEY = Pattern.compile("^ISSUE(?:RESOLVED)?:(\\d+)");
    private static final Pattern ORDER_TASK_REF = Pattern.compile("^order:(\\d+):(?:fulfil|review)$");

    private DeepLinks() {
    }

    public static DeepLink forNotification(NotificationEntity n) {
        if (n == null) {
            return DeepLink.NONE;
        }

        Long caseId = n.getCaseRecordId();

        return switch (n.getCategory()) {
            case ORDER_CREATED, ORDER_CLAIMED, ORDER_DEADLINE_NEAR, ORDER_OVERDUE, ORDER_BLOCKED, ORDER_READY_FOR_BMS, ORDER_COMPLETED,
                 ORDER_CANCELLED, ORDER_ESCALATED -> DeepLink.patient(caseId, PatientTab.ORDERS, orderOf(n), null);
            case WORKFLOW_BLOCKER, WORKFLOW_UNBLOCKED -> DeepLink.patient(caseId, PatientTab.ISSUES, null, issueOf(n));
            case INCOMING_STUDY_REVIEW, DEMOGRAPHIC_MISMATCH, INCOMPLETE_TRANSFER, PROTOCOL_VALIDATION_FAILED, STUDY_RECEIVED ->
                    n.getStudyId() != null ? DeepLink.study(n.getStudyId()) : DeepLink.patient(caseId, PatientTab.DEFAULT);
            case TASK_ASSIGNED, TASK_DUE_SOON, TASK_OVERDUE -> n.getTaskId() != null ? DeepLink.task(n.getTaskId())
                    : DeepLink.patient(caseId, PatientTab.DEFAULT);
            case THIRD_PARTY_FAILURE -> DeepLink.patient(caseId, PatientTab.THIRD_PARTY);
            case SECURE_SHARE_EXPIRING, SECURE_SHARE_DELIVERY_FAILED -> DeepLink.patient(caseId, PatientTab.FILES);
            case SYSTEM_HEALTH -> DeepLink.route("manage/health");
            case EMAIL_DELIVERY_FAILED -> DeepLink.route("manage/alerts");
            case CASE_ASSIGNED, SLA_EXCEEDED, TURNAROUND_EXCEEDED, TURNAROUND_APPROACHING, PATIENT_CREATED, IMAGES_RECEIVED,
                 PROCESSING_STARTED, CASE_PROCESSED, CASE_COMPLETED -> DeepLink.patient(caseId, PatientTab.OVERVIEW);
        };
    }

    public static DeepLink forTask(CaseTaskEntity t) {
        if (t == null) {
            return DeepLink.NONE;
        }

        Long caseId = t.getCaseRecordId();
        TaskSource source = t.getSourceType() == null ? TaskSource.MANUAL : t.getSourceType();

        if (source == TaskSource.ORDER) {
            Long orderId = firstGroup(ORDER_TASK_REF, t.getSourceRef());

            if (caseId != null && orderId != null) {
                return DeepLink.patient(caseId, PatientTab.ORDERS, orderId, null);
            }
        }

        if (caseId != null && t.getRelatedIssueId() != null) {
            return DeepLink.patient(caseId, PatientTab.ISSUES, null, t.getRelatedIssueId());
        }

        if (source == TaskSource.INCOMING_STUDY) {
            Long study = parse(t.getSourceRef());

            if (study != null) {
                return DeepLink.study(study);
            }
        }

        // any other task about a patient opens the patient where the case is in its workflow; a task about no patient has no target
        return caseId == null ? DeepLink.NONE : DeepLink.patient(caseId, PatientTab.DEFAULT);
    }

    /** The id of the order a notification is about: the stored one, else the one inside its key. */
    static Long orderOf(NotificationEntity n) {
        return n.getOrderId() != null ? n.getOrderId() : firstGroup(ORDER_KEY, n.getDedupeKey());
    }

    static Long issueOf(NotificationEntity n) {
        return n.getIssueId() != null ? n.getIssueId() : firstGroup(ISSUE_KEY, n.getDedupeKey());
    }

    private static Long firstGroup(Pattern pattern, String text) {
        if (text == null) {
            return null;
        }

        Matcher m = pattern.matcher(text);

        return m.find() ? parse(m.group(1)) : null;
    }

    private static Long parse(String value) {
        try {
            return value == null ? null : Long.valueOf(value.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
