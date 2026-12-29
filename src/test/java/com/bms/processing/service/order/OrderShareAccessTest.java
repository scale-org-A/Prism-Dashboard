package com.bms.processing.service.order;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import com.bms.processing.model.OrderType;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.EmailService;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.SecureShareService;
import com.bms.processing.service.SecureShareService.CreatedSecureShare;
import com.bms.processing.service.order.PatientOrderService.NewOrder;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * BMS may share the files of an order that Prism handed over, and nothing else. Checked both on the rule itself and through
 * the real guard of the existing secure-share service, which keeps working unchanged for ADMIN and USER.
 */
@DataJpaTest(properties = {"spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "prism.external-base-url=https://example.invalid"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({OrderShareAccess.class, SecureShareService.class, PatientOrderService.class, OrderTasks.class, OrderShareRevoker.class,
        CaseRecordService.class, CaseIssueService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class,
        OrderShareAccessTest.Config.class})
class OrderShareAccessTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-19T15:00:00Z"));
        }
    }

    @Autowired OrderShareAccess access;
    @Autowired SecureShareService shareService;
    @Autowired PatientOrderService orders;
    @Autowired PatientOrderRepository orderRepository;
    @Autowired PatientOrderFileRepository orderFiles;
    @Autowired PatientFileRepository patientFiles;
    @Autowired CaseSecureShareRepository shares;
    @Autowired CaseRecordRepository cases;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean EmailService emailService;
    @MockitoBean NotificationService notificationService;

    private CaseRecordEntity patient;
    private CaseRecordEntity otherPatient;
    private PatientOrderEntity order;
    private PatientFileEntity raw;
    private PatientFileEntity processed;
    private PatientFileEntity ordinary;

    @BeforeEach
    void setUp() {
        patient = cases.save(SyntheticData.adultCase("SHR1"));
        otherPatient = cases.save(SyntheticData.adultCase("SHR2"));

        as("bms-one", "GROUP_BMS");
        order = orders.create(new NewOrder(patient.getId(), OrderType.LINKS, null, null));

        raw = file(patient.getId(), "raw.zip");
        processed = file(patient.getId(), "processed.zip");
        ordinary = file(patient.getId(), "report.pdf");

        link(order, raw, OrderFileKind.RAW, false);
        link(order, processed, OrderFileKind.PROCESSED, false);
    }

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        jdbc.update("delete from case_secure_share_file");
        jdbc.update("delete from case_secure_share");
        jdbc.update("delete from patient_order_event");
        jdbc.update("delete from patient_order_file");
        jdbc.update("delete from patient_order");
        jdbc.update("delete from patient_file");
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");
    }

    private static Authentication as(String name, String... authorities) {
        Authentication authentication = new TestingAuthenticationToken(name, "n/a", authorities);
        SecurityContextHolder.getContext().setAuthentication(authentication);

        return authentication;
    }

    private PatientFileEntity file(Long caseId, String name) {
        PatientFileEntity f = new PatientFileEntity();

        f.setCaseRecordId(caseId);
        f.setFileName(name);
        f.setOriginalFileName(name);
        f.setFileType("Archive");
        f.setSource("Order Upload");
        f.setStoragePath("/nonexistent/" + name);

        return patientFiles.save(f);
    }

    private void link(PatientOrderEntity forOrder, PatientFileEntity file, OrderFileKind kind, boolean purged) {
        PatientOrderFileEntity l = new PatientOrderFileEntity();

        l.setOrderId(forOrder.getId());
        l.setPatientFileId(file.getId());
        l.setKind(kind);
        l.setUploadedAt(Instant.parse("2026-10-19T15:00:00Z"));
        l.setPurgedAt(purged ? Instant.parse("2026-10-20T00:00:00Z") : null);
        orderFiles.save(l);
    }

    /** Prism claims and sends the order, as it would in practice. */
    private void handOver() {
        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        orders.claim(order.getId(), orderRepository.findById(order.getId()).orElseThrow().getVersion());
        orders.submitToBms(order.getId(), orderRepository.findById(order.getId()).orElseThrow().getVersion());
    }

    private Set<PatientFileEntity> set(PatientFileEntity... files) {
        return new HashSet<>(Set.of(files));
    }

    private CreatedSecureShare share(Set<PatientFileEntity> files, String createdBy) {
        return shareService.createShare(patient, "Recipient", "recipient@example.invalid", files, LocalDateTime.of(2026, 11, 30, 12, 0),
                true, true, 5, createdBy);
    }

    // ------------------------------------------------------------ the rule

    @Test
    void bmsMayShareTheOrderFilesOnlyOnceTheOrderIsHandedOver() {
        Authentication bms = as("bms-one", "GROUP_BMS");

        assertFalse(access.mayShare(bms, patient, set(raw, processed)), "Prism is still preparing it");

        handOver();
        bms = as("bms-one", "GROUP_BMS");

        assertTrue(access.mayShare(bms, patient, set(raw)));
        assertTrue(access.mayShare(bms, patient, set(raw, processed)));
    }

    @Test
    void anAdministratorMayShareAHandedOverOrderToo() {
        handOver();

        assertTrue(access.mayShare(as("boss", "ROLE_ADMIN"), patient, set(raw)));
    }

    @Test
    void everyFileMustBelongToTheOrderSoAnOrdinaryFileMakesTheWholeShareRefused() {
        handOver();
        Authentication bms = as("bms-one", "GROUP_BMS");

        assertFalse(access.mayShare(bms, patient, set(raw, ordinary)));
        assertFalse(access.mayShare(bms, patient, set(ordinary)));
    }

    @Test
    void theFilesMustBelongToTheSamePatientAsTheShare() {
        handOver();
        Authentication bms = as("bms-one", "GROUP_BMS");

        assertFalse(access.mayShare(bms, otherPatient, set(raw)), "the share is for another patient");

        PatientFileEntity wrongCase = file(otherPatient.getId(), "misfiled.zip");
        link(order, wrongCase, OrderFileKind.RAW, false);

        assertFalse(access.mayShare(bms, patient, set(wrongCase)), "a file of another patient is never shared under this one");
    }

    @Test
    void aPurgedFileOrACancelledOrderCannotBeShared() {
        handOver();
        Authentication bms = as("bms-one", "GROUP_BMS");

        PatientFileEntity gone = file(patient.getId(), "gone.zip");
        link(order, gone, OrderFileKind.RAW, true);

        assertFalse(access.mayShare(bms, patient, set(gone)));

        orders.cancel(order.getId(), orderRepository.findById(order.getId()).orElseThrow().getVersion(), "no longer needed");

        assertFalse(access.mayShare(bms, patient, set(raw)));
    }

    @Test
    void peopleWhoMayNotPlaceOrdersAndEmptyRequestsAreRefused() {
        handOver();

        assertFalse(access.mayShare(as("prism-one", "ROLE_USER", "GROUP_PRISM"), patient, set(raw)), "Prism staff use the general sharing right");
        assertFalse(access.mayShare(as("viewer", "ROLE_VIEWER"), patient, set(raw)));
        assertFalse(access.mayShare(as("sysadmin", "ROLE_SYSTEM_ADMIN"), patient, set(raw)));

        Authentication bms = as("bms-one", "GROUP_BMS");

        assertFalse(access.mayShare(bms, patient, Set.of()));
        assertFalse(access.mayShare(bms, patient, null));
        assertFalse(access.mayShare(bms, null, set(raw)));
        assertFalse(access.mayShare(null, patient, set(raw)));
    }

    // ------------------------------------------------------------ through the existing share service

    @Test
    void bmsCreatesAShareOfAHandedOverOrderThroughTheExistingService() {
        handOver();
        as("bms-one", "GROUP_BMS");

        CreatedSecureShare created = share(set(raw, processed), "bms-one");

        assertNotNull(created.rawToken());
        assertEquals(patient.getId(), created.share().getCaseRecord().getId());
        assertEquals(2, shares.findFilesByShareId(created.share().getId()).size());
    }

    @Test
    void bmsCannotSharePrismsFilesBeforeHandoverOrAnythingElseOfThePatient() {
        as("bms-one", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> share(set(raw), "bms-one"), "before the handover");

        handOver();
        as("bms-one", "GROUP_BMS");

        assertThrows(AccessDeniedException.class, () -> share(set(ordinary), "bms-one"), "a patient file that is not part of an order");
        assertThrows(AccessDeniedException.class, () -> share(set(raw, ordinary), "bms-one"));
    }

    @Test
    void bmsCannotRecordAnotherPersonAsTheCreatorOfAShare() {
        handOver();
        as("bms-one", "GROUP_BMS");

        assertThrows(AccessDeniedException.class, () -> share(set(raw), "somebody-else"));
    }

    @Test
    void theGeneralSharingRightOfAdminAndUserIsUnchanged() {
        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        assertNotNull(share(set(ordinary), "prism-one"));

        as("boss", "ROLE_ADMIN");
        assertNotNull(share(set(ordinary, raw), "boss"));

        as("viewer", "ROLE_VIEWER");
        assertThrows(AccessDeniedException.class, () -> share(set(ordinary), "viewer"));

        as("some-bms-without-order-rights-to-this", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> share(set(ordinary), "some-bms-without-order-rights-to-this"));
    }

    @Test
    void bmsMayRevokeItsOwnOrderShareButNotAnotherUsersOrAnOrdinaryShare() {
        handOver();
        as("bms-one", "GROUP_BMS");

        CreatedSecureShare mine = share(set(raw), "bms-one");

        as("bms-two", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> shareService.revokeShare(mine.share().getId(), "bms-two"), "someone else's share");

        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        CreatedSecureShare ordinaryShare = share(set(ordinary), "prism-one");

        as("bms-one", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> shareService.revokeShare(ordinaryShare.share().getId(), "bms-one"), "not an order share");
        assertThrows(AccessDeniedException.class, () -> shareService.revokeShare(mine.share().getId(), "someone-else"), "wrong name recorded");

        shareService.revokeShare(mine.share().getId(), "bms-one");

        assertNotNull(shares.findById(mine.share().getId()).orElseThrow().getRevokedAt());
    }

    @Test
    void cancellingTheOrderRevokesTheSharesAlreadySent() {
        handOver();
        as("bms-one", "GROUP_BMS");

        CreatedSecureShare created = share(set(raw, processed), "bms-one");

        assertNull(shares.findById(created.share().getId()).orElseThrow().getRevokedAt());

        orders.cancel(order.getId(), orderRepository.findById(order.getId()).orElseThrow().getVersion(), "ordered by mistake");

        CaseSecureShareEntity after = shares.findById(created.share().getId()).orElseThrow();

        assertNotNull(after.getRevokedAt(), "the link that was already emailed stops working");
    }
}
