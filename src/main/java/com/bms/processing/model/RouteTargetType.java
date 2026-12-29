package com.bms.processing.model;

/** Who a notification route or escalation rule addresses. */
public enum RouteTargetType {
    /** Every user with the given role (for example ADMIN, USER, SYSTEM_ADMIN). */
    ROLE,
    /** Every user in the given organization group (for example BMS, PRISM). */
    GROUP,
    /** One user, by Keycloak subject. */
    USER,
    /** The owner of the case the notification is about. */
    CASE_OWNER,
    /** The assignee of the task the notification is about. */
    TASK_ASSIGNEE
}
