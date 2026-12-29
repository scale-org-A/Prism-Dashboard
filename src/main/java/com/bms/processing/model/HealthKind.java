package com.bms.processing.model;

/** What a health component checks. {@code external} kinds contact another system and therefore start disabled. */
public enum HealthKind {
    DATABASE("Database", false),
    APPLICATION("Application", false),
    FILE_STORAGE("File storage", false),
    EMAIL_OUTBOX("Email queue", false),
    SCHEDULED_JOB("Scheduled job", false),
    KEYCLOAK("Keycloak", true),
    DISCOVERY_ENDPOINT("Archive (study queries)", true),
    DICOM_ECHO("DICOM connection (C-ECHO)", true),
    SMTP("Email server", true);

    private final String label;
    private final boolean external;

    HealthKind(String label, boolean external) {
        this.label = label;
        this.external = external;
    }

    public String label() {
        return label;
    }

    public boolean isExternal() {
        return external;
    }
}
