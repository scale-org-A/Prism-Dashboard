package com.bms.processing.service.notification;

import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Everything needed to publish a notification. Title and body MUST be generic: no patient names, identifiers or free text
 * entered by staff; they appear in emails and previews. dedupeKey should identify the underlying event so that
 * repeating the call is harmless.
 *
 * @param explicitRecipients Keycloak subjects that always receive it (the new assignee, the share creator ...)
 * @param caseOwnerUserId    the owner of the case concerned, if known; used by CASE_OWNER routes
 * @param taskAssigneeUserId the assignee of the task concerned, if known; used by TASK_ASSIGNEE routes
 * @param actorUserId        the person whose action caused it; they are not notified of their own action

 * @param orderId           the patient order concerned, if any: what a click on the notification opens
 * @param issueId           the case issue concerned, if any
 * @param attributes         facts about the event that automation rules may filter on or print (order type, vendor, deadline ...).
 *                           Short generic text only, never patient data; see {@link #ORDER_TYPE} and the other keys
 */
public record NotificationRequest(
        NotificationCategory category,
        NotificationSeverity severity,
        String title,
        String body,
        Long caseId,
        Long taskId,
        Long studyId,
        Long orderId,
        Long issueId,
        String siteName,
        String dedupeKey,
        Set<String> explicitRecipients,
        String caseOwnerUserId,
        String taskAssigneeUserId,
        String actorUserId,
        Map<String, String> attributes
) {

    public static final String ORDER_TYPE = "orderType";
    public static final String VENDOR = "vendor";
    public static final String DEADLINE = "deadline";
    public static final String ISSUE_TYPE = "issueType";
    /** The "how early" threshold, in hours, an approaching-deadline notification was published for. */
    public static final String THRESHOLD_HOURS = "thresholdHours";

    public NotificationRequest {
        attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
    }

    /** 10202026 With the severity the category is announced with by default (see {@link DefaultSeverities}). */
    public static NotificationRequest of(NotificationCategory category, String dedupeKey) {
        return of(category, DefaultSeverities.of(category), dedupeKey);
    }

    public static NotificationRequest of(NotificationCategory category, NotificationSeverity severity, String dedupeKey) {
        return new NotificationRequest(category, severity, category.label(), null, null, null, null, null, null, null, dedupeKey,
                Set.of(), null, null, null, Map.of());
    }

    public NotificationRequest withCase(Long caseId, String siteName, String ownerUserId) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, ownerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    public NotificationRequest withTask(Long taskId, String assigneeUserId) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, caseOwnerUserId, assigneeUserId, actorUserId, attributes);
    }

    public NotificationRequest withStudy(Long studyId) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    public NotificationRequest withOrder(Long orderId) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    public NotificationRequest withIssue(Long issueId) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    public NotificationRequest withRecipients(Set<String> recipients) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                recipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    public NotificationRequest withActor(String actorUserId) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    /** The same request under another identity (used for a condition that starts again after it ended). */
    public NotificationRequest withDedupeKey(String newKey) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, newKey,
                explicitRecipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    public NotificationRequest withText(String title, String body) {
        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, attributes);
    }

    /** Adds one fact about the event; a null or blank value is not added. */
    public NotificationRequest withAttribute(String key, String value) {
        if (value == null || value.isBlank()) {
            return this;
        }

        Map<String, String> more = new HashMap<>(attributes);
        more.put(key, value);

        return new NotificationRequest(category, severity, title, body, caseId, taskId, studyId, orderId, issueId, siteName, dedupeKey,
                explicitRecipients, caseOwnerUserId, taskAssigneeUserId, actorUserId, more);
    }

    public String attribute(String key) {
        return attributes.get(key);
    }
}
