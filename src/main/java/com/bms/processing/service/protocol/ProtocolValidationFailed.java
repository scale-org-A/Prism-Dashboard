package com.bms.processing.service.protocol;

/**
 * A study has just failed its protocol validation. Carries ids only; the notification text is generic. {@code fingerprint}
 * identifies the series set that failed, so the same failure is announced once however often it is re-evaluated.
 */
public record ProtocolValidationFailed(Long validationId, Long studyId, Long caseId, String siteName, String fingerprint) {
}
