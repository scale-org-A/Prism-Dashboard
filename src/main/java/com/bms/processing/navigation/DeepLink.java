package com.bms.processing.navigation;

/**
 * 10202026 Where a click on a task or a notification should take the person, as ids only (never a patient name, never text that
 * was typed by staff). One value type for the Tasks page, the bell and the Notifications page, built by {@link DeepLinks} and
 * carried out by {@link DeepLinkNavigator}.
 *
 * <ul>
 *   <li>{@link Kind#PATIENT}: the patient dialog of {@code caseId}, on {@code tab}, with the order or the issue selected when given</li>
 *   <li>{@link Kind#STUDY}: the intake candidate (a discovered study) {@code studyId} in Upcoming</li>
 *   <li>{@link Kind#TASK}: the task itself, for a task that belongs to no patient</li>
 *   <li>{@link Kind#ROUTE}: an existing page, for events that are about the system rather than a patient</li>
 *   <li>{@link Kind#NONE}: nothing to open</li>
 * </ul>
 * Following a link only opens something. It never completes a task, resolves an issue or moves a case.
 */
public record DeepLink(Kind kind, Long caseId, PatientTab tab, Long orderId, Long issueId, Long studyId, Long taskId, String route) {

    public enum Kind { PATIENT, STUDY, TASK, ROUTE, NONE }

    public static final DeepLink NONE = new DeepLink(Kind.NONE, null, null, null, null, null, null, null);

    public static DeepLink patient(Long caseId, PatientTab tab) {
        return patient(caseId, tab, null, null);
    }

    public static DeepLink patient(Long caseId, PatientTab tab, Long orderId, Long issueId) {
        return caseId == null ? NONE : new DeepLink(Kind.PATIENT, caseId, tab == null ? PatientTab.DEFAULT : tab, orderId, issueId, null, null, null);
    }

    public static DeepLink study(Long studyId) {
        return studyId == null ? NONE : new DeepLink(Kind.STUDY, null, null, null, null, studyId, null, null);
    }

    public static DeepLink task(Long taskId) {
        return taskId == null ? NONE : new DeepLink(Kind.TASK, null, null, null, null, null, taskId, null);
    }

    public static DeepLink route(String route) {
        return route == null || route.isBlank() ? NONE : new DeepLink(Kind.ROUTE, null, null, null, null, null, null, route);
    }

    public boolean isNavigable() {
        return kind != Kind.NONE;
    }
}
