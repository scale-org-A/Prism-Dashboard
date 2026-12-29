package com.bms.processing.service;

import java.time.Instant;

/**
 * A vendor status on a case changed (IMEKA, DURAMAP or NEUROREADER). Published by {@link CaseStatusEventListener} for
 * every change, whichever code made it. Carries ids and statuses only. Listeners should use AFTER_COMMIT phase.
 */
public record VendorStatusChangedEvent(Long caseId, String vendor, String fromStatus, String toStatus, Instant at) {
}
