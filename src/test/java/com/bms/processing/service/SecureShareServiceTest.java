package com.bms.processing.service;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.mail.MailSendException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        SecureShareService.class,
        AuditEventService.class,
        // the share guard also asks the order rules (BMS may share handed-over order files), so the slice needs them
        com.bms.processing.service.order.OrderShareAccess.class,
        com.bms.processing.config.AccessPolicy.class,
        SecureShareServiceTest.Config.class
})
class SecureShareServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("prism.external-base-url", () -> "https://prism.example.test");
    }

    @Autowired SecureShareService service;
    @Autowired CaseSecureShareRepository shareRepository;
    @Autowired CaseRecordRepository caseRepository;
    @Autowired PatientFileRepository fileRepository;
    @Autowired AuditEventRepository auditRepository;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean EmailService emailService;

    private CaseRecordEntity patient;
    private PatientFileEntity file;
    private String token;
    private Long shareId;

    @BeforeEach
    @WithMockUser(roles = "USER")
    void setUp() {
        reset(emailService);
        patient = caseRepository.save(SyntheticData.adultCase("S1"));
        file = newFile(patient);
        createShare(null);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from case_secure_share_file");
        jdbc.update("delete from case_secure_share");
        jdbc.update("delete from patient_file");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
    }

    // ------------------------------------------------------------ verification code limits

    @Test
    void wrongCodeAttemptsArePersistedAndEventuallyBlockEvenTheCorrectCode() {
        String code = requestCode();

        for (int i = 1; i <= SecureShareService.ACCESS_CODE_MAX_ATTEMPTS; i++) {
            assertThrows(SecureShareAccessException.class,
                    () -> service.verifyAccessCode(token, "000000".equals(code) ? "111111" : "000000"));
            assertEquals(i, reload().getAccessCodeAttempts(),
                    "failed attempts must be committed, not rolled back with the exception");
        }

        var ex = assertThrows(SecureShareAccessException.class,
                () -> service.verifyAccessCode(token, code));
        assertTrue(ex.getMessage().contains("Too many"), ex.getMessage());
        assertNull(reload().getVerifiedAt());
    }

    @Test
    void requestingNewCodesDoesNotResetTheLifetimeFailureBudgetAndEventuallyLocksTheShare() {
        String wrong = "000000";

        for (int round = 0; round < 3; round++) {
            String code = requestCode();
            String guess = wrong.equals(code) ? "111111" : wrong;

            for (int i = 0; i < SecureShareService.ACCESS_CODE_MAX_ATTEMPTS; i++) {
                assertThrows(SecureShareAccessException.class,
                        () -> service.verifyAccessCode(token, guess));
            }

            clock.advance(SecureShareService.ACCESS_CODE_RESEND_COOLDOWN.plusSeconds(1));
        }

        assertNotNull(reload().getLockedAt(), "15 cumulative failures lock the share");

        var ex = assertThrows(SecureShareAccessException.class, () -> service.validateToken(token));
        assertTrue(ex.getMessage().contains("locked"), ex.getMessage());
        assertFalse(service.isActive(reload()));
        assertTrue(auditRepository.findAll().stream().anyMatch(e -> "SECURE_SHARE_LOCKED".equals(e.getEventType())));
    }

    @Test
    void correctCodeVerifiesOnceAndCannotBeReplayed() {
        String code = requestCode();

        CaseSecureShareEntity verified = service.verifyAccessCode(token, code);

        assertNotNull(verified.getVerifiedAt());
        assertNull(reload().getAccessCodeHash(), "the code must be discarded after use");

        assertThrows(SecureShareAccessException.class,
                () -> service.verifyAccessCode(token, code));
    }

    @Test
    void codeExpiresAfterTenMinutes() {
        String code = requestCode();

        clock.advance(SecureShareService.ACCESS_CODE_TTL.plusSeconds(1));

        var ex = assertThrows(SecureShareAccessException.class,
                () -> service.verifyAccessCode(token, code));
        assertTrue(ex.getMessage().contains("expired"), ex.getMessage());
    }

    @Test
    void codeResendsAreRateLimited() {
        requestCode();

        // inside the cooldown
        assertThrows(SecureShareAccessException.class, () -> service.sendAccessCode(token));

        // up to the hourly cap
        for (int sent = 1; sent < SecureShareService.ACCESS_CODE_MAX_SENDS_PER_WINDOW; sent++) {
            clock.advance(SecureShareService.ACCESS_CODE_RESEND_COOLDOWN.plusSeconds(1));
            requestCode();
        }

        clock.advance(SecureShareService.ACCESS_CODE_RESEND_COOLDOWN.plusSeconds(1));
        var ex = assertThrows(SecureShareAccessException.class, () -> service.sendAccessCode(token));
        assertTrue(ex.getMessage().contains("Too many codes"), ex.getMessage());

        // a fresh window allows sending again
        clock.advance(SecureShareService.ACCESS_CODE_SEND_WINDOW);
        assertDoesNotThrow(this::requestCode);
    }

    @Test
    void emailFailureIssuesNoCodeAndDoesNotConsumeTheSendBudget() {
        doThrow(new MailSendException("smtp down"))
                .when(emailService).sendSecureShareAccessCode(anyString(), anyString(), anyString());

        assertThrows(SecureShareDeliveryException.class, () -> service.sendAccessCode(token));

        CaseSecureShareEntity after = reload();
        assertNull(after.getAccessCodeHash(), "a code nobody received must not exist");
        assertEquals(0, after.getAccessCodeSendCount());
    }

    // ------------------------------------------------------------ share state

    @Test
    void revokedShareStopsWorkingImmediatelyEvenAfterVerification() {
        String code = requestCode();
        service.verifyAccessCode(token, code);

        asUser(() -> service.revokeShare(shareId, "staff"));

        assertThrows(SecureShareAccessException.class, () -> service.validateToken(token));
        assertThrows(SecureShareAccessException.class,
                () -> service.getAuthorizedFile(reload(), file.getId()));
        assertThrows(SecureShareAccessException.class,
                () -> service.recordDownload(reload(), file.getId()));
        assertTrue(auditRepository.findAll().stream().anyMatch(e -> "SECURE_SHARE_REVOKED".equals(e.getEventType())));
    }

    @Test
    void shareExpiresAtItsExpirationTime() {
        assertDoesNotThrow(() -> service.validateToken(token));

        clock.advance(Duration.ofDays(8));

        assertThrows(SecureShareAccessException.class, () -> service.validateToken(token));
    }

    @Test
    void sharesBecomeUnavailableWhilePatientIsPendingDeletion() {
        CaseRecordEntity record = caseRepository.findById(patient.getId()).orElseThrow();
        record.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        caseRepository.save(record);

        var ex = assertThrows(SecureShareAccessException.class, () -> service.validateToken(token));
        assertTrue(ex.getMessage().contains("no longer available"), ex.getMessage());
    }

    @Test
    void downloadLimitCannotBeExceeded() {
        asUser(() -> service.revokeShare(shareId, "staff"));
        createShare(1);

        CaseSecureShareEntity share = service.validateToken(token);
        service.recordDownload(share, file.getId());

        assertThrows(SecureShareAccessException.class,
                () -> service.recordDownload(service.validateToken(token), file.getId()));
        assertEquals(1, reload().getDownloadCount());
    }

    @Test
    void onlyFilesIncludedInTheShareAreAuthorized() {
        PatientFileEntity otherFileSamePatient = newFile(patient);

        CaseSecureShareEntity share = service.validateToken(token);

        assertEquals(file.getId(), service.getAuthorizedFile(share, file.getId()).getId());
        assertThrows(SecureShareAccessException.class,
                () -> service.getAuthorizedFile(share, otherFileSamePatient.getId()));
        assertThrows(SecureShareAccessException.class,
                () -> service.getAuthorizedFile(share, 987654L));
    }

    @Test
    void unknownOrBlankTokensAreRejected() {
        assertThrows(SecureShareAccessException.class, () -> service.validateToken("not-a-real-token"));
        assertThrows(SecureShareAccessException.class, () -> service.validateToken(" "));
        assertThrows(SecureShareAccessException.class, () -> service.validateToken(null));
    }

    @Test
    void tokenIsStoredOnlyAsAHash() {
        CaseSecureShareEntity stored = reload();

        assertFalse(stored.getTokenHash().contains(token));
        assertEquals(64, stored.getTokenHash().length());
    }

    // ------------------------------------------------------------ creation

    @Test
    @WithMockUser(roles = "USER")
    void failedLinkEmailRevokesTheNewShareSoNoUndeliveredLinkStaysActive() {
        doThrow(new MailSendException("smtp down"))
                .when(emailService).sendSecureShareLink(anyString(), anyString(), anyString(), any());

        assertThrows(SecureShareDeliveryException.class, () ->
                service.createAndSendShare(
                        patient, "Recipient", "r@example.test", Set.of(file),
                        LocalDateTime.now(clock).plusDays(3), true, true, null, "staff"));

        assertTrue(shareRepository.findAll().stream()
                        .filter(s -> !s.getId().equals(shareId))
                        .allMatch(s -> s.getRevokedAt() != null),
                "the share whose email failed must be revoked");
    }

    @Test
    @WithMockUser(roles = "USER")
    void sharesCannotBeCreatedForPatientsPendingDeletion() {
        patient.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);

        assertThrows(IllegalArgumentException.class, () ->
                service.createShare(patient, "Recipient", "r@example.test", Set.of(file),
                        LocalDateTime.now(clock).plusDays(3), true, true, null, "staff"));
    }

    @Test
    @WithMockUser(roles = "USER")
    void sharesCannotIncludeFilesOfAnotherPatient() {
        CaseRecordEntity other = caseRepository.save(SyntheticData.adultCase("S2"));
        PatientFileEntity foreign = newFile(other);

        assertThrows(IllegalArgumentException.class, () ->
                service.createShare(patient, "Recipient", "r@example.test", Set.of(file, foreign),
                        LocalDateTime.now(clock).plusDays(3), true, true, null, "staff"));
    }

    @Test
    @WithMockUser(roles = "VIEWER")
    void viewersCannotCreateRevokeOrListShares() {
        assertThrows(AccessDeniedException.class, () ->
                service.createShare(patient, "Recipient", "r@example.test", Set.of(file),
                        LocalDateTime.now(clock).plusDays(3), true, true, null, "viewer"));
        assertThrows(AccessDeniedException.class, () -> service.revokeShare(shareId, "viewer"));
        assertThrows(AccessDeniedException.class, () -> service.findByCase(patient));
    }

    @Test
    void auditTrailNeverContainsTokensCodesOrRecipientAddresses() {
        String code = requestCode();
        service.verifyAccessCode(token, code);

        for (var event : auditRepository.findAll()) {
            String text = String.valueOf(event.getMessage()) + event.getOldValue() + event.getNewValue()
                    + event.getCreatedBy();
            assertFalse(text.contains(token), "raw token leaked into audit");
            assertFalse(text.contains(code), "verification code leaked into audit");
            assertFalse(text.contains("recipient@example.test"), "recipient address leaked into audit");
        }
    }

    // ------------------------------------------------------------ helpers

    private String requestCode() {
        reset(emailService);
        service.sendAccessCode(token);

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(emailService).sendSecureShareAccessCode(anyString(), anyString(), code.capture());
        return code.getValue();
    }

    private CaseSecureShareEntity reload() {
        return shareRepository.findById(shareId).orElseThrow();
    }

    private PatientFileEntity newFile(CaseRecordEntity owner) {
        PatientFileEntity row = new PatientFileEntity();
        row.setCaseRecordId(owner.getId());
        row.setFileName("x.pdf");
        row.setOriginalFileName("report.pdf");
        row.setFileType("PDF");
        row.setSource("Manual Upload");
        row.setStoragePath("/nonexistent/x.pdf");
        return fileRepository.save(row);
    }

    private void createShare(Integer maxDownloads) {
        asUser(() -> {
            var created = service.createShare(
                    patient, "Recipient", "recipient@example.test", Set.of(file),
                    LocalDateTime.now(clock).plusDays(7), true, true, maxDownloads, "staff");
            token = created.rawToken();
            shareId = created.share().getId();
        });
    }

    private void asUser(Runnable action) {
        var context = org.springframework.security.core.context.SecurityContextHolder.createEmptyContext();
        context.setAuthentication(new org.springframework.security.authentication.TestingAuthenticationToken(
                "staff", "n/a", "ROLE_USER"));
        var previous = org.springframework.security.core.context.SecurityContextHolder.getContext();
        org.springframework.security.core.context.SecurityContextHolder.setContext(context);
        try {
            action.run();
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.setContext(previous);
        }
    }
}
