package com.bms.processing.model;

import java.util.Optional;

/**
 * The organization responsible for a case right now. It is never stored: it follows from the workflow status, so it
 * cannot disagree with it.
 *
 * <pre>
 * UPCOMING, VERIFYING, ACQUIRED, PROCESSING   Prism
 * PROCESSED, COMPLETED                        BMS
 * ON_HOLD, MISSING_DATA, RESCAN_REQUIRED,
 * REPORT_CORRECTION_REQUIRED                  Prism   (the problems are Prism's to fix: data, rescans, processing, reports)
 * CANCELLED                                   nobody
 * </pre>
 */
public enum OwningTeam {
    PRISM("Prism"),
    BMS("BMS");

    private final String label;

    OwningTeam(String label) {
        this.label = label;
    }

    public String label() {
        return label;
    }

    /** The group or role name that marks a person as a member of this team. */
    public String groupName() {
        return name();
    }

    public static Optional<OwningTeam> forStatus(PatientStatus status) {
        if (status == null) {
            return Optional.empty();
        }

        return switch (status) {
            case UPCOMING, VERIFYING, ACQUIRED, PROCESSING, ON_HOLD, MISSING_DATA, RESCAN_REQUIRED, REPORT_CORRECTION_REQUIRED ->
                    Optional.of(PRISM);
            case PROCESSED, COMPLETED -> Optional.of(BMS);
            case CANCELLED -> Optional.empty();
        };
    }

    /**
     * Whether a person who moves a case from {@code from} to {@code to} becomes its operator: marking images received
     * (UPCOMING or VERIFYING to ACQUIRED) and any move into PROCESSING. Other moves never pick an operator.
     */
    public static boolean pickOperator(PatientStatus from, PatientStatus to) {
        if (to == PatientStatus.PROCESSING) {
            return from != PatientStatus.PROCESSING;
        }

        return to == PatientStatus.ACQUIRED && (from == PatientStatus.UPCOMING || from == PatientStatus.VERIFYING);
    }
}
