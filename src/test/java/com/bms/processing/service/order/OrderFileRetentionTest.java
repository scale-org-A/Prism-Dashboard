package com.bms.processing.service.order;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import com.bms.processing.model.OrderType;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.repository.PatientOrderEventRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.EmailService;
import com.bms.processing.service.FileCleanupService;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.SecureShareService;
import com.bms.processing.service.SecureShareService.CreatedSecureShare;
import com.bms.processing.service.order.PatientOrderService.NewOrder;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** How long the ZIP files of finished orders are kept, and what removing them touches; plus removal with a deleted patient. */
@DataJpaTest(properties = {"spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "prism.external-base-url=https://example.invalid",
        "prism.orders.zip-retention-days=30"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({OrderFileRetention.class, OrderFileService.class, OrderCasePurger.class, SecureShareService.class, OrderShareAccess.class,
        JobRunRecorder.class, PatientOrderService.class, OrderTasks.class, OrderShareRevoker.class, CaseRecordService.class,
        CaseIssueService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class, FileCleanupService.class,
        OrderFileRetentionTest.Config.class})
class OrderFileRetentionTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-19T15:00:00Z"));
        }
    }

    @TempDir
    static Path root;

    @DynamicPropertySource
    static void storage(DynamicPropertyRegistry registry) {
        registry.add("prism.files.storage-path", () -> root.toString());
    }

    @Autowired OrderFileRetention retention;
    @Autowired OrderCasePurger purger;
    @Autowired OrderFileService files;
    @Autowired PatientOrderService orders;
    @Autowired SecureShareService shareService;
    @Autowired PatientOrderRepository orderRepository;
    @Autowired PatientOrderFileRepository orderFiles;
    @Autowired PatientOrderEventRepository orderEvents;
    @Autowired PatientFileRepository patientFiles;
    @Autowired CaseSecureShareRepository shares;
    @Autowired CaseRecordRepository cases;
    @Autowired AuditEventRepository audit;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;

    @MockitoBean EmailService emailService;
    @MockitoBean NotificationService notificationService;

    private CaseRecordEntity patient;

    @BeforeEach
    void setUp() {
        clock.set(Instant.parse("2026-10-19T15:00:00Z"));
        patient = cases.save(SyntheticData.adultCase("RET1"));
    }

    @AfterEach
    void tearDown() throws IOException {
        SecurityContextHolder.clearContext();
        jdbc.update("delete from file_cleanup_task");
        jdbc.update("delete from case_secure_share_file");
        jdbc.update("delete from case_secure_share");
        jdbc.update("delete from patient_order_event");
        jdbc.update("delete from patient_order_file");
        jdbc.update("delete from patient_order");
        jdbc.update("delete from patient_file");
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from scheduled_job_run");
        jdbc.update("delete from case_record");

        Path folder = root.resolve("patient-files");

        if (Files.exists(folder)) {
            try (Stream<Path> all = Files.walk(folder)) {
                all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static void as(String name, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(name, "n/a", authorities));
    }

    private static byte[] zip(String name) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try (ZipOutputStream out = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            out.putNextEntry(new ZipEntry(name));
            out.write(1);
            out.closeEntry();
        }

        return bytes.toByteArray();
    }

    /** A LINKS order with a raw and a processed ZIP, handed to BMS. */
    private PatientOrderEntity readyOrder(CaseRecordEntity forPatient) throws IOException {
        as("bms-one", "GROUP_BMS");
        PatientOrderEntity order = orders.create(new NewOrder(forPatient.getId(), OrderType.LINKS, null, null));

        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        order = orders.claim(order.getId(), version(order));
        files.uploadZip(order.getId(), OrderFileKind.RAW, "raw.zip", new ByteArrayInputStream(zip("raw.txt")));
        files.uploadZip(order.getId(), OrderFileKind.PROCESSED, "processed.zip", new ByteArrayInputStream(zip("processed.txt")));

        return orders.submitToBms(order.getId(), version(order));
    }

    private long version(PatientOrderEntity order) {
        return orderRepository.findById(order.getId()).orElseThrow().getVersion();
    }

    private PatientOrderEntity completed(PatientOrderEntity ready) {
        as("bms-one", "GROUP_BMS");

        return orders.complete(ready.getId(), version(ready));
    }

    private long storedFiles() throws IOException {
        Path folder = root.resolve("patient-files");

        if (!Files.exists(folder)) {
            return 0;
        }

        try (Stream<Path> all = Files.walk(folder)) {
            return all.filter(Files::isRegularFile).count();
        }
    }

    private void daysLater(long days) {
        clock.advance(Duration.ofDays(days));
    }

    // ------------------------------------------------------------ the retention rule

    @Test
    void theFilesOfACompletedOrderAreRemovedOnlyAfterTheRetentionPeriod() throws IOException {
        PatientOrderEntity order = completed(readyOrder(patient));

        assertEquals(2, storedFiles());

        daysLater(29);
        assertTrue(retention.removeExpired().startsWith("0 file(s)"), "29 days after completion: still kept");
        assertEquals(2, storedFiles());

        daysLater(2);
        assertTrue(retention.removeExpired().startsWith("2 file(s)"), "31 days after completion: removed");

        assertEquals(0, storedFiles(), "the stored files are gone");
        assertEquals(0, patientFiles.count(), "and so are their patient-file rows");
        assertTrue(orderFiles.findByOrderIdOrderByUploadedAtAscIdAsc(order.getId()).stream().allMatch(l -> l.getPurgedAt() != null),
                "the links stay, marked removed, as the record that the files existed");
        assertNotNull(orderRepository.findById(order.getId()).orElseThrow(), "the order itself stays");
    }

    @Test
    void aCancelledOrderIsTreatedLikeACompletedOne() throws IOException {
        PatientOrderEntity ready = readyOrder(patient);

        as("bms-one", "GROUP_BMS");
        orders.cancel(ready.getId(), version(ready), "ordered by mistake");

        daysLater(31);
        retention.removeExpired();

        assertEquals(0, storedFiles());
    }

    @Test
    void anOrderThatIsStillOpenNeverLosesItsFilesHoweverOldItIs() throws IOException {
        readyOrder(patient); // READY_FOR_BMS: BMS has not completed it

        daysLater(400);
        retention.removeExpired();

        assertEquals(2, storedFiles());
    }

    @Test
    void aPatientUnderLegalHoldKeepsItsFilesUntilTheHoldIsReleased() throws IOException {
        completed(readyOrder(patient));

        CaseRecordEntity held = cases.findById(patient.getId()).orElseThrow();
        held.setLegalHold(true);
        cases.save(held);

        daysLater(60);

        assertTrue(retention.removeExpired().contains("1 order(s) on legal hold"));
        assertEquals(2, storedFiles());

        held.setLegalHold(false);
        cases.save(held);

        retention.removeExpired();

        assertEquals(0, storedFiles());
    }

    @Test
    void removingTheFilesRevokesTheSharesAndTakesTheFilesOutOfThem() throws IOException {
        PatientOrderEntity ready = readyOrder(patient);
        Set<PatientFileEntity> shared = new HashSet<>(patientFiles.findAll());

        as("bms-one", "GROUP_BMS");
        CreatedSecureShare created = shareService.createShare(patient, "Recipient", "recipient@example.invalid", shared,
                LocalDateTime.of(2027, 1, 31, 12, 0), true, true, 5, "bms-one");

        completed(ready);
        daysLater(31);
        retention.removeExpired();

        var share = shares.findById(created.share().getId()).orElseThrow();

        assertNotNull(share.getRevokedAt(), "the link no longer works");
        assertEquals(List.of(), shares.findFilesByShareId(share.getId()), "and points at no file");
    }

    @Test
    void removalIsRecordedWithoutNamesAndRunningItTwiceChangesNothingMore() throws IOException {
        PatientOrderEntity order = completed(readyOrder(patient));

        daysLater(31);
        SecurityContextHolder.clearContext(); // the scheduler thread has no signed-in user, so the audit keeps SYSTEM
        retention.removeExpired();

        String second = retention.removeExpired();

        assertTrue(second.startsWith("0 file(s)"), second);
        assertEquals(1, orderEvents.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId()).stream().filter(e -> e.getEventType().equals("FILES_REMOVED")).count());

        var removed = audit.findAll().stream().filter(e -> e.getEventType().equals("ORDER_FILES_REMOVED")).toList();

        assertEquals(1, removed.size());
        assertEquals("SYSTEM", removed.get(0).getCreatedBy());
        assertFalse(removed.get(0).getMessage().contains("raw.zip"));
    }

    @Test
    void theScheduledRunIsRecordedAsAJobWithCountsOnly() throws IOException {
        completed(readyOrder(patient));
        daysLater(31);

        retention.run();

        String detail = jdbc.queryForObject("select detail from scheduled_job_run where job_name = ?", String.class, OrderFileRetention.JOB_NAME);

        assertEquals("2 file(s) removed, 0 order(s) on legal hold", detail);
    }

    // ------------------------------------------------------------ permanent deletion of the patient

    @Test
    void permanentlyDeletingAPatientRemovesItsOrdersButNotAnotherPatientsOrders() throws IOException {
        CaseRecordEntity other = cases.save(SyntheticData.adultCase("RET2"));
        PatientOrderEntity mine = readyOrder(patient);
        PatientOrderEntity theirs = readyOrder(other);

        purger.purge(patient.getId());

        assertTrue(orderRepository.findById(mine.getId()).isEmpty());
        assertEquals(List.of(), orderEvents.findByOrderIdOrderByCreatedAtAscIdAsc(mine.getId()));
        assertEquals(List.of(), orderFiles.findByOrderIdOrderByUploadedAtAscIdAsc(mine.getId()));

        assertTrue(orderRepository.findById(theirs.getId()).isPresent());
        assertFalse(orderEvents.findByOrderIdOrderByCreatedAtAscIdAsc(theirs.getId()).isEmpty());
        assertEquals(2, orderFiles.findByOrderIdOrderByUploadedAtAscIdAsc(theirs.getId()).size());
    }

    @Test
    void purgingAPatientWithoutOrdersIsHarmless() {
        purger.purge(patient.getId());
        purger.purge(987_654L);

        assertNull(orderRepository.findAll().stream().findAny().orElse(null));
    }
}
