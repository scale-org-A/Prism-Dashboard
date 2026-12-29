package com.bms.processing.service;

import com.bms.processing.entity.EmailTemplateEntity;
import com.bms.processing.repository.NotificationRecipientRepository;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.service.notification.legacy.LegacyEmailCoverage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.List;

@Service
public class NotificationService {

    private final EmailService emailService;
    private final NotificationRecipientRepository notificationRecipientRepository;
    private final EmailTemplateService emailTemplateService;
    private final CaseIssueService caseIssueService;
    private final com.bms.processing.service.notification.EmailOutboxService outbox;

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);

    /** 10202026 Optional so that the service still builds without the automation engine: nothing is skipped then. */
    private LegacyEmailCoverage coverage;

    // pulls email service, recipients, and saved templates
    public NotificationService(
            EmailService emailService,
            NotificationRecipientRepository notificationRecipientRepository,
            EmailTemplateService emailTemplateService,
            CaseIssueService caseIssueService,
            com.bms.processing.service.notification.EmailOutboxService outbox
    ) {
        this.emailService = emailService;
        this.notificationRecipientRepository = notificationRecipientRepository;
        this.emailTemplateService = emailTemplateService;
        this.caseIssueService = caseIssueService;
        this.outbox = outbox;
    }

    @Autowired(required = false)
    void setCoverage(LegacyEmailCoverage coverage) {
        this.coverage = coverage;
    }

    @PreAuthorize("@access.canManageNotifications(authentication)")
    public void sendTestNotification(String to) {
        emailService.sendTestEmail(to);
    }

    // group sending method with final subject/body. Sends one email per workflow event updated 6082026
    public void sendToGroup(
                String groupName,
                String subject,
                String body
        ) {
        sendToGroup(groupName, subject, body, java.util.Set.of());
    }

    /**
     * 10202026 {@code alreadyEmailed} holds the addresses (lower case) that an automation rule emails about the same event: they are left out
     * here, so a person receives one message for it, from the new mechanism, and not two. Everybody else is sent exactly what they always were.
     */
    private void sendToGroup(
                String groupName,
                String subject,
                String body,
                java.util.Set<String> alreadyEmailed
        ) {
        List<String> toRecipients =
                notificationRecipientRepository
                        .findByGroupNameAndEnabledTrue(groupName)
                        .stream()
                        .filter(recipient ->
                                !"CC".equalsIgnoreCase(recipient.getRecipientType())
                        )
                        .map(recipient -> recipient.getEmailAddress())
                        .filter(address -> !covered(address, alreadyEmailed))
                        .toList();

        List<String> ccRecipients =
                notificationRecipientRepository
                        .findByGroupNameAndEnabledTrue(groupName)
                        .stream()
                        .filter(recipient ->
                                "CC".equalsIgnoreCase(recipient.getRecipientType())
                        )
                        .map(recipient -> recipient.getEmailAddress())
                        .filter(address -> !covered(address, alreadyEmailed))
                        .toList();

        if (!alreadyEmailed.isEmpty()) {
            log.info("Earlier email for {}: addresses an automation rule already emails are left out", groupName);
        }

        // do not send if nobody is in TO
        if (toRecipients.isEmpty()) {
                return;
        }

        // 10162026 queued in the durable outbox: survives an SMTP outage and a restart, and is retried by the dispatcher
        outbox.enqueue(toRecipients, ccRecipients, subject, body, null, null);
    }

    public void notifyCaseFinalized(CaseRecordEntity record) {
        String issueSummary = caseIssueService.buildActiveIssueSummary(record);

        sendTemplateToGroup(
                "CASE_FINALIZED",
                "Prism Dashboard: Patient Processed",
                "Patient processed and ready for review: {{patientName}}\n\n{{issueSummary}}",
                record.getPatientFirstName() + " " + record.getPatientLastName(),
                record.getPatientId(),
                record.getSiteName(),
                "Processed",
                "",
                issueSummary
        );
    }

    public void notifyCaseCompleted(CaseRecordEntity record) {
        String issueSummary = caseIssueService.buildActiveIssueSummary(record);

        sendTemplateToGroup(
                "CASE_COMPLETED",
                "Prism Dashboard: Case Completed",
                "Case completed for {{patientName}}\n\n{{issueSummary}}",
                record.getPatientFirstName() + " " + record.getPatientLastName(),
                record.getPatientId(),
                record.getSiteName(),
                "Completed",
                "",
                issueSummary
        );
    }

    // template-backed send path
    private void sendTemplateToGroup(
            String groupName,
            String fallbackSubject,
            String fallbackBody,
            String patientName,
            String patientId,
            String sitename,
            String status,
            String errorMessage,
            String issueSummary
    ) {
        EmailTemplateEntity template =
                emailTemplateService.findByKey(groupName)
                        .orElse(null);

        // use UI template if present, otherwise old safe default
        // 10162026 patient names and identifiers never go in a subject line (see SubjectPhiGuard)
        String subject = com.bms.processing.service.notification.SubjectPhiGuard.sanitize(
                template != null ? template.getSubject() : fallbackSubject, patientName, patientId);

        String body = template != null
                ? template.getBody()
                : fallbackBody;

        subject = replaceTemplateVariables(
                subject,
                patientName,
                patientId,
                status,
                errorMessage,
                sitename,
                issueSummary
        );

        body = replaceTemplateVariables(
                body,
                patientName,
                patientId,
                status,
                errorMessage,
                sitename,
                issueSummary
        );

        sendToGroup(groupName, subject, body, coverage == null ? java.util.Set.of() : coverage.coveredAddresses(groupName, sitename));
    }

    private static boolean covered(String address, java.util.Set<String> alreadyEmailed) {
        return address != null && alreadyEmailed.contains(address.trim().toLowerCase(java.util.Locale.ROOT));
    }

    // placeholder replacement for now
    private String replaceTemplateVariables(
            String value,
            String patientName,
            String patientId,
            String status,
            String errorMessage,
            String siteName,
            String issueSummary
    ) {
        if (value == null) {
            return "";
        }

        return value
                .replace("{{patientName}}", safe(patientName))
                .replace("{{patientId}}", safe(patientId))
                .replace("{{status}}", safe(status))
                .replace("{{errorMessage}}", safe(errorMessage))
                .replace("{{siteName}}", safe(siteName))
                .replace("{{issueSummary}}", safe(issueSummary));
    }

    // keeps emails from saying null
    private String safe(String value) {
        return value == null ? "" : value;
    }

    public void notifyCaseCompleted(String patientName) {
        sendTemplateToGroup(
                "CASE_COMPLETED",
                "Prism Dashboard: Case Completed",
                "Case completed for {{patientName}}",
                patientName,
                "",
                "",
                "Completed",
                "",
                ""
        );
    }

    public void notifyPatientCreated(String patientName) {
        sendTemplateToGroup(
                "PATIENT_CREATED",
                "Prism Dashboard: Patient Created",
                "Patient created: {{patientName}}",
                patientName,
                "",
                "",
                "Upcoming",
                "",
                ""
        );
    }

    public void notifyCaseFinalized(String patientName) {
        sendTemplateToGroup(
                "CASE_FINALIZED",
                "Prism Dashboard: Patient Processed",
                "Patient processed and ready for review: {{patientName}}",
                patientName,
                "",
                "",
                "Processed",
                "",
                ""
        );
    }

    public void notifyCaseError(String patientName, String errorMessage) {
        sendTemplateToGroup(
                "CASE_ERROR",
                "Prism Dashboard: Error Reported",
                "Error reported for {{patientName}}\n\n{{errorMessage}}",
                patientName,
                "",
                "",
                "Error",
                errorMessage,
                ""
        );
    }
}