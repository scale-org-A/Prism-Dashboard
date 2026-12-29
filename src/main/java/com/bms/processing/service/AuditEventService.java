package com.bms.processing.service;

import org.springframework.security.access.prepost.PreAuthorize;
import com.bms.processing.entity.AuditEventEntity;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.entity.CaseRecordEntity;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class AuditEventService {

    private final AuditEventRepository auditEventRepository;

    public AuditEventService(
            AuditEventRepository auditEventRepository
    ) {
        this.auditEventRepository = auditEventRepository;
    }

    //updated 7012026 with timeline event for audit types
    public void logEvent(
            Long caseRecordId,
            String eventType,
            String message,
            String oldValue,
            String newValue,
            String createdBy,
            Boolean timelineEvent
    ) {

        AuditEventEntity event = new AuditEventEntity();

        event.setCaseRecordId(caseRecordId);
        event.setEventType(eventType);
        event.setMessage(message);
        event.setOldValue(oldValue);
        event.setNewValue(newValue);
        event.setCreatedBy(resolveActor(createdBy));
        event.setCreatedAt(LocalDateTime.now());

        event.setTimelineEvent(timelineEvent);

        auditEventRepository.save(event);
    }

    //db backed auditing for user activity for patient sensitive stuff - 7012026
    public void logCaseAction(
            String eventType,
            CaseRecordEntity caseRecord,
            String targetName,
            String oldValue,
            String newValue,
            String createdBy,
            Boolean timelineEvent
    ) {
        if (caseRecord == null) {
            return;
        }

        String patientInitials = buildPatientInitials(caseRecord);
        String patientId = caseRecord.getPatientId() == null
                ? "UNKNOWN"
                : caseRecord.getPatientId();

        String message = createdBy
                + " - "
                + eventType
                + " - "
                + patientInitials
                + " "
                + patientId;

        if (targetName != null && !targetName.isBlank()) {
            message += " - " + targetName;
        }

        if (oldValue != null && newValue != null) {
            message += " - " + oldValue + " to " + newValue;
        }

        logEvent(
                caseRecord.getId(),
                eventType,
                message,
                oldValue,
                newValue,
                createdBy,
                timelineEvent
        );
    }

    //admin specific auditing for review - 7012026
    public void logAdminAuditEvent(
            String eventType,
            CaseRecordEntity caseRecord,
            String targetName,
            String oldValue,
            String newValue,
            String createdBy
    ) {
        logCaseAction(
                eventType,
                caseRecord,
                targetName,
                oldValue,
                newValue,
                createdBy,
                false
        );
    }

    //general timeline - 7012026
    public void logTimelineEvent(
            String eventType,
            CaseRecordEntity caseRecord,
            String targetName,
            String oldValue,
            String newValue,
            String createdBy
    ) {
        logCaseAction(
                eventType,
                caseRecord,
                targetName,
                oldValue,
                newValue,
                createdBy,
                true
        );
    }

    /**
     * Many transitions pass the literal "SYSTEM" because the service layer does not know the caller.
     * When a user is signed in, record that user instead, so the audit trail shows who actually acted.
     * Background work with no authenticated user stays "SYSTEM".
     */
    static String resolveActor(String requested) {
        boolean generic = requested == null || requested.isBlank() || "SYSTEM".equalsIgnoreCase(requested.trim());

        if (!generic) {
            return requested;
        }

        var authentication = org.springframework.security.core.context.SecurityContextHolder.getContext().getAuthentication();

        if (authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken)
                && authentication.getName() != null
                && !authentication.getName().isBlank()) {
            return authentication.getName();
        }

        return requested == null || requested.isBlank() ? "SYSTEM" : requested;
    }

    private String buildPatientInitials(
            com.bms.processing.entity.CaseRecordEntity caseRecord
    ) {
        String firstInitial = caseRecord.getPatientFirstName() != null
                && !caseRecord.getPatientFirstName().isBlank()
                ? caseRecord.getPatientFirstName().substring(0, 1).toUpperCase()
                : "?";

        String lastInitial = caseRecord.getPatientLastName() != null
                && !caseRecord.getPatientLastName().isBlank()
                ? caseRecord.getPatientLastName().substring(0, 1).toUpperCase()
                : "?";

        return firstInitial + "." + lastInitial + ".";
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<AuditEventEntity> getRecentEvents() {
        return auditEventRepository.findTop50ByOrderByCreatedAtDesc();
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<AuditEventEntity> getCaseEvents(Long caseRecordId) {
        return auditEventRepository
                .findByCaseRecordIdAndTimelineEventTrueOrderByCreatedAtDesc(caseRecordId);
    }

    @PreAuthorize("@access.isAdmin(authentication)")
    public List<AuditEventEntity> getRecentAuditEvents() {
        return auditEventRepository
                .findTop500ByOrderByCreatedAtDesc();
    }

    /**
     * 10162026 Phase 2.1: only the events that belong to no case (configuration, account and system changes). Patient
     * events always carry a case id, even after the patient is deleted, so this never returns one. It is what a system
     * administrator, who reads no patient data, sees in the audit log.
     */
    @PreAuthorize("@access.canReadAdministrativeAudit(authentication)")
    public List<AuditEventEntity> getRecentAdministrativeAuditEvents() {
        return auditEventRepository
                .findTop500ByCaseRecordIdIsNullOrderByCreatedAtDesc();
    }
}