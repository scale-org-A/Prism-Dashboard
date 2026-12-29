package com.bms.processing.config;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.NotificationRecipientEntity;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseCorrectionRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.repository.NotificationRecipientRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.repository.SiteRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.DicomConfigService;
import com.bms.processing.service.NotificationRecipientService;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.PatientFileService;
import com.bms.processing.service.SiteService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * Who may call what, checked through the real Spring Security method interceptors (not by reading annotations).
 * A call counts as "allowed" if it gets past the authorization check; it may still fail on its own arguments.
 */
@SpringJUnitConfig(AuthorizationMatrixTest.Config.class)
class AuthorizationMatrixTest {

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean AccessPolicy access() {
            return new AccessPolicy(true);
        }

        @Bean CaseRecordService caseRecordService() {
            return new CaseRecordService(mock(CaseRecordRepository.class), mock(AuditEventService.class),
                    mock(NotificationService.class), mock(CaseIssueService.class),
                    mock(CaseSecureShareRepository.class), mock(CaseCorrectionRepository.class),
                    mock(com.bms.processing.repository.DiscoveredStudyRepository.class));
        }

        @Bean PatientFileService patientFileService(CaseRecordService cases) {
            return new PatientFileService(mock(PatientFileRepository.class), cases, mock(CurrentUserService.class),
                    "pdf", 1);
        }

        @Bean SiteService siteService() {
            return new SiteService(mock(SiteRepository.class));
        }

        @Bean DicomConfigService dicomConfigService() {
            return new DicomConfigService(mock(DicomConfigRepository.class));
        }

        @Bean NotificationRecipientService notificationRecipientService() {
            return new NotificationRecipientService(mock(NotificationRecipientRepository.class));
        }
    }

    @Autowired CaseRecordService cases;
    @Autowired PatientFileService files;
    @Autowired SiteService sites;
    @Autowired DicomConfigService dicom;
    @Autowired NotificationRecipientService notifications;

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private void signedInWith(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("someone", "n/a", authorities));
    }

    private static boolean allowed(Runnable call) {
        try {
            call.run();
            return true;
        } catch (AccessDeniedException | org.springframework.security.core.AuthenticationException ex) {
            return false;
        } catch (IllegalArgumentException ex) {
            // no Authentication object at all: the security expression cannot be evaluated, so the call fails closed
            return !String.valueOf(ex.getMessage()).startsWith("Failed to evaluate expression");
        } catch (RuntimeException ex) {
            return true; // got past authorization, then failed on its own terms
        } catch (Throwable ex) {
            return true;
        }
    }

    private static void quietly(ThrowingRunnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException(ex);
        }
    }

    interface ThrowingRunnable {
        void run() throws Exception;
    }

    private Map<String, Boolean> outcomes() {
        CaseRecordEntity record = new CaseRecordEntity();
        record.setPatientStatus(PatientStatus.PROCESSING);

        Map<String, Boolean> results = new java.util.LinkedHashMap<>();
        results.put("read cases", allowed(() -> cases.findAll()));
        results.put("edit case", allowed(() -> cases.saveEditedCase(record)));
        results.put("start processing", allowed(() -> cases.startProcessing(record)));
        results.put("create upcoming case", allowed(() -> cases.createUpcomingCase(record)));
        results.put("mark completed", allowed(() -> cases.markCompleted(record)));
        results.put("invoice date", allowed(() -> cases.updateInvoiceSentDate(record, LocalDate.now(), "u")));
        results.put("admin override", allowed(() -> cases.adminOverrideWorkflowStatus(record, PatientStatus.ACQUIRED, "r", "u")));
        results.put("upload file", allowed(() -> quietly(() ->
                files.saveManualFile(1L, "a.pdf", null, 1, new ByteArrayInputStream(new byte[]{1}), "x"))));
        results.put("read sites", allowed(() -> sites.getAllSites()));
        results.put("save site", allowed(() -> sites.save(new SiteEntity())));
        results.put("read dicom config", allowed(() -> dicom.findAll()));
        results.put("save dicom config", allowed(() -> dicom.save(new DicomConfigEntity())));
        results.put("manage notifications", allowed(() -> notifications.save(new NotificationRecipientEntity())));
        return results;
    }

    private void assertAllowed(Map<String, Boolean> actual, String... expectedAllowed) {
        List<String> expected = List.of(expectedAllowed);
        List<String> mismatches = new ArrayList<>();

        actual.forEach((action, ok) -> {
            if (ok != expected.contains(action)) {
                mismatches.add(action + " expected " + expected.contains(action) + " but was " + ok);
            }
        });

        assertEquals(List.of(), mismatches);
    }

    @Test
    void administratorsCanDoEverythingExceptManageIntegrationsWithoutBeingInPrism() {
        signedInWith("ROLE_ADMIN");

        assertAllowed(outcomes(), "read cases", "edit case", "start processing", "create upcoming case",
                "mark completed", "invoice date", "admin override", "upload file", "read sites", "save site",
                "read dicom config");
    }

    @Test
    void prismAdministratorsAlsoManageDicomAndNotifications() {
        signedInWith("ROLE_ADMIN", "GROUP_PRISM");

        assertAllowed(outcomes(), "read cases", "edit case", "start processing", "create upcoming case",
                "mark completed", "invoice date", "admin override", "upload file", "read sites", "save site",
                "read dicom config", "save dicom config", "manage notifications");
    }

    @Test
    void usersEditTheWorkflowButNotAdministrativeOrBillingFunctions() {
        signedInWith("ROLE_USER");

        assertAllowed(outcomes(), "read cases", "edit case", "start processing", "create upcoming case",
                "mark completed", "upload file", "read sites", "save site", "read dicom config");
    }

    @Test
    void viewersAreReadOnlyEverywhere() {
        signedInWith("ROLE_VIEWER");

        assertAllowed(outcomes(), "read cases", "read sites");
    }

    @Test
    void bmsStaffCompleteCasesAndBillButCannotEditClinicalFieldsOrManageIntegrations() {
        signedInWith("GROUP_BMS");

        assertAllowed(outcomes(), "read cases", "create upcoming case", "mark completed", "invoice date",
                "upload file", "read sites", "save site");
    }

    @Test
    void accountsWithoutAnyApplicationRoleCanDoNothing() {
        signedInWith("ROLE_OFFLINE_ACCESS", "ROLE_UMA_AUTHORIZATION");

        assertAllowed(outcomes());
    }

    @Test
    void anonymousAndUnauthenticatedCallersCanDoNothing() {
        assertAllowed(outcomes());

        SecurityContextHolder.getContext().setAuthentication(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS")));
        assertAllowed(outcomes());
    }

    @Test
    void policyDecisionsAreCaseInsensitiveAboutNothingAndStrictAboutAuthorityNames() {
        AccessPolicy policy = new AccessPolicy(true);

        var lower = new TestingAuthenticationToken("x", "n/a", "role_admin", "ADMIN", "group_bms");
        assertFalse(policy.canRead(lower), "only exact ROLE_/GROUP_ authority names count");
        assertFalse(policy.isAdmin(lower));

        var exact = new TestingAuthenticationToken("x", "n/a", "ROLE_ADMIN");
        assertTrue(policy.isAdmin(exact));
    }

    @Test
    void theEmergencySwitchStillRequiresAuthentication() {
        AccessPolicy open = new AccessPolicy(false);

        assertTrue(open.canEdit(new TestingAuthenticationToken("x", "n/a", "ROLE_NOTHING")));
        assertFalse(open.canEdit(null));
        assertFalse(open.canRead(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))));
    }
}
