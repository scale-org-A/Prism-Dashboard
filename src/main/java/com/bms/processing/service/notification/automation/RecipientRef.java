package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.RecipientRefEntity;

/** A recipient entry as the services and the editor handle it: a kind and, where the kind needs one, a value. */
public record RecipientRef(RecipientKind kind, String value) {

    public static RecipientRef of(RecipientRefEntity entity) {
        return new RecipientRef(entity.getKind(), entity.getValue());
    }

    public static RecipientRef user(String subject) {
        return new RecipientRef(RecipientKind.USER, subject);
    }

    public static RecipientRef role(String role) {
        return new RecipientRef(RecipientKind.ROLE, role);
    }

    public static RecipientRef group(String keycloakGroup) {
        return new RecipientRef(RecipientKind.KEYCLOAK_GROUP, keycloakGroup);
    }

    public static RecipientRef external(String email) {
        return new RecipientRef(RecipientKind.EXTERNAL_EMAIL, email);
    }

    public static RecipientRef savedGroup(Long groupId) {
        return new RecipientRef(RecipientKind.GROUP, String.valueOf(groupId));
    }

    public static final RecipientRef RESPONSIBLE_ORGANIZATION = new RecipientRef(RecipientKind.RESPONSIBLE_ORGANIZATION, null);
    public static final RecipientRef CASE_OPERATOR = new RecipientRef(RecipientKind.CASE_OPERATOR, null);
    public static final RecipientRef SITE_CONTACTS = new RecipientRef(RecipientKind.SITE_CONTACTS, null);
}
