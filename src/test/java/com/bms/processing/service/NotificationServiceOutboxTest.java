package com.bms.processing.service;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.EmailTemplateEntity;
import com.bms.processing.entity.NotificationRecipientEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRecipientRepository;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * The older group emails ("case completed", "error reported" ...) now go through the durable outbox instead of being
 * sent inside the caller's request, and their template variables and subjects are filled in correctly.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationService.class, EmailOutboxService.class, NotificationServiceOutboxTest.Config.class})
class NotificationServiceOutboxTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired NotificationService service;
    @Autowired NotificationRecipientRepository recipients;
    @Autowired EmailOutboxRepository outbox;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean EmailService emailService;
    @MockitoBean EmailTemplateService templates;
    @MockitoBean CaseIssueService issues;

    @BeforeEach
    void setUp() {
        when(templates.findByKey(anyString())).thenReturn(Optional.empty());
        when(issues.buildActiveIssueSummary(any())).thenReturn("");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from notification_recipient");
        Mockito.reset(emailService, templates, issues);
    }

    private void recipient(String group, String address, String type, boolean enabled) {
        NotificationRecipientEntity r = new NotificationRecipientEntity();
        r.setGroupName(group);
        r.setEmailAddress(address);
        r.setRecipientType(type);
        r.setEnabled(enabled);
        recipients.save(r);
    }

    private static EmailTemplateEntity template(String subject, String body) {
        EmailTemplateEntity t = new EmailTemplateEntity();
        t.setTemplateKey("x");
        t.setSubject(subject);
        t.setBody(body);
        t.setEnabled(true);
        return t;
    }

    @Test
    void aGroupEmailIsQueuedWithToAndCcAndNothingIsSentInline() throws Exception {
        recipient("CASE_ERROR", "to1@example.test", "TO", true);
        recipient("CASE_ERROR", "cc1@example.test", "CC", true);
        recipient("CASE_ERROR", "off@example.test", "TO", false);
        recipient("CASE_COMPLETED", "other@example.test", "TO", true);

        service.notifyCaseError("Synthetic Patient", "Vendor timed out");

        assertEquals(1, outbox.count());
        EmailOutboxEntity mail = outbox.findAll().get(0);
        assertEquals("to1@example.test", mail.getToAddresses());
        assertEquals("cc1@example.test", mail.getCcAddresses());
        assertEquals(EmailOutboxStatus.PENDING, mail.getStatus());
        assertTrue(mail.getBody().contains("Vendor timed out"));
        verify(emailService, never()).sendEmail(anyList(), anyList(), anyString(), anyString());
    }

    @Test
    void noRecipientsMeansNothingIsQueued() {
        service.notifyCaseError("Synthetic Patient", "Vendor timed out");

        assertEquals(0, outbox.count());
    }

    @Test
    void aSubjectTemplateThatNamesThePatientIsStrippedOfThePatientButTheBodyKeepsIt() {
        recipient("CASE_FINALIZED", "to1@example.test", "TO", true);
        when(templates.findByKey("CASE_FINALIZED")).thenReturn(Optional.of(
                template("Processed - {{patientName}} ({{patientId}})", "Ready: {{patientName}}")));

        service.notifyCaseFinalized("Synthetic Patient");

        EmailOutboxEntity mail = outbox.findAll().get(0);
        assertEquals("Processed", mail.getSubject());
        assertFalse(mail.getSubject().contains("Synthetic"));
        assertEquals("Ready: Synthetic Patient", mail.getBody(), "the body goes only to the configured group and is unchanged");
    }

    @Test
    void siteStatusAndErrorTextLandInTheirOwnPlaceholders() {
        recipient("CASE_FINALIZED", "to1@example.test", "TO", true);
        when(templates.findByKey("CASE_FINALIZED")).thenReturn(Optional.of(
                template("Site {{siteName}} is {{status}}", "site=[{{siteName}}] status=[{{status}}] error=[{{errorMessage}}]")));

        CaseRecordEntity record = new CaseRecordEntity();
        record.setPatientFirstName("Synthetic");
        record.setPatientLastName("Patient");
        record.setPatientId("TEST-1");
        record.setSiteName("Site A");

        service.notifyCaseFinalized(record);

        EmailOutboxEntity mail = outbox.findAll().get(0);
        assertEquals("Site Site A is Processed", mail.getSubject());
        assertEquals("site=[Site A] status=[Processed] error=[]", mail.getBody(),
                "regression: site name and error message used to be passed in swapped positions");
    }

    @Test
    void theTestEmailStillGoesStraightToTheMailServer() {
        service.sendTestNotification("someone@example.test");

        verify(emailService).sendTestEmail("someone@example.test");
        assertEquals(0, outbox.count());
    }
}
