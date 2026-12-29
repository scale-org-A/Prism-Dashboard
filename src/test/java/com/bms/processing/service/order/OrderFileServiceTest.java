package com.bms.processing.service.order;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.OrderType;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.repository.PatientOrderEventRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.FileCleanupService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.NotificationService;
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
import org.springframework.security.access.AccessDeniedException;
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
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Uploading, removing and downloading the ZIP files of a download-links order, against real files in a temporary folder. */
@DataJpaTest(properties = {"spring.jpa.database-platform=org.hibernate.dialect.H2Dialect", "prism.orders.max-zip-size-mb=1",
        "prism.orders.max-zip-entries=50", "prism.orders.max-zip-uncompressed-mb=100"})
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({OrderFileService.class, PatientOrderService.class, OrderTasks.class, OrderShareRevoker.class, CaseRecordService.class,
        CaseIssueService.class, AuditEventService.class, CurrentUserService.class, AccessPolicy.class, FileCleanupService.class,
        OrderFileServiceTest.Config.class})
class OrderFileServiceTest {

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

    @Autowired OrderFileService files;
    @Autowired PatientOrderService orders;
    @Autowired PatientOrderRepository orderRepository;
    @Autowired PatientOrderFileRepository orderFiles;
    @Autowired PatientOrderEventRepository history;
    @Autowired PatientFileRepository patientFiles;
    @Autowired CaseRecordRepository cases;
    @Autowired AuditEventRepository audit;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean NotificationService notificationService;

    private Long caseId;
    private PatientOrderEntity order;

    @BeforeEach
    void setUp() throws IOException {
        caseId = cases.save(SyntheticData.adultCase("ZIP1")).getId();
        as("bms-one", "GROUP_BMS");
        order = orders.create(new NewOrder(caseId, OrderType.LINKS, null, null));
        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        order = orders.claim(order.getId(), fresh().getVersion());
    }

    @AfterEach
    void tearDown() throws IOException {
        SecurityContextHolder.clearContext();
        jdbc.update("delete from file_cleanup_task");
        jdbc.update("delete from patient_order_event");
        jdbc.update("delete from patient_order_file");
        jdbc.update("delete from patient_order");
        jdbc.update("delete from patient_file");
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from audit_event");
        jdbc.update("delete from case_record");

        Path patientFolder = root.resolve("patient-files");

        if (Files.exists(patientFolder)) {
            try (Stream<Path> all = Files.walk(patientFolder)) {
                all.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete());
            }
        }
    }

    private static void as(String name, String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken(name, "n/a", authorities));
    }

    private PatientOrderEntity fresh() {
        return orderRepository.findById(order.getId()).orElseThrow();
    }

    private static byte[] zipBytes(String... names) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("synthetic content".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }

        return bytes.toByteArray();
    }

    private PatientOrderFileEntity upload(OrderFileKind kind, String name, byte[] content) throws IOException {
        return files.uploadZip(order.getId(), kind, name, new ByteArrayInputStream(content));
    }

    private List<String> storedZips() throws IOException {
        Path folder = root.resolve("patient-files").resolve(caseId.toString());

        if (!Files.exists(folder)) {
            return List.of();
        }

        try (Stream<Path> all = Files.list(folder)) {
            return all.map(p -> p.getFileName().toString()).sorted().toList();
        }
    }

    // ------------------------------------------------------------ uploading

    @Test
    void aValidZipIsStoredAsAPatientFileLinkedToTheOrder() throws IOException {
        PatientOrderFileEntity link = upload(OrderFileKind.RAW, "raw-data.zip", zipBytes("scan/001.dcm"));

        PatientFileEntity file = patientFiles.findById(link.getPatientFileId()).orElseThrow();

        assertEquals(OrderFileKind.RAW, link.getKind());
        assertEquals(order.getId(), link.getOrderId());
        assertEquals("raw-data.zip", file.getOriginalFileName());
        assertEquals("Order Upload", file.getSource());
        assertEquals("application/zip", file.getContentType());
        assertEquals(caseId, file.getCaseRecordId());
        assertEquals("prism-one", file.getUploadedBy());
        assertTrue(file.getFileName().matches("[0-9a-f-]{36}\\.zip"), "stored under a generated name, never the uploaded one: " + file.getFileName());

        Path stored = Path.of(file.getStoragePath());

        assertTrue(Files.isRegularFile(stored));
        assertEquals(root.resolve("patient-files").resolve(caseId.toString()).toAbsolutePath().normalize(), stored.getParent());
        assertEquals(Files.size(stored), file.getFileSize());
        assertEquals(List.of(file.getFileName()), storedZips(), "no temporary file is left behind");
    }

    @Test
    void anUploadIsInTheOrderHistoryAndTheAuditWithoutTheFileName() throws IOException {
        upload(OrderFileKind.PROCESSED, "Smith-John-processed.zip", zipBytes("a.txt"));

        assertTrue(history.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId()).stream().anyMatch(e -> e.getEventType().equals("FILE_ADDED")));

        String audited = audit.findAll().stream().map(e -> e.getEventType() + " " + e.getMessage()).reduce("", (a, b) -> a + "\n" + b);

        assertTrue(audited.contains("ORDER_FILE_ADDED"));
        assertFalse(audited.contains("Smith"), "a file name can hold a patient name, so it is not audited");
    }

    @Test
    void onlyTheHolderOfAnInProgressLinksOrderMayUpload() throws IOException {
        byte[] content = zipBytes("a.txt");

        as("prism-two", "ROLE_USER", "GROUP_PRISM");
        assertThrows(InvalidWorkflowTransitionException.class, () -> upload(OrderFileKind.RAW, "a.zip", content), "held by someone else");

        as("bms-one", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> upload(OrderFileKind.RAW, "a.zip", content), "BMS does not fulfil");

        as("boss", "ROLE_ADMIN");
        assertEquals(OrderFileKind.RAW, upload(OrderFileKind.RAW, "a.zip", content).getKind(), "an administrator may");

        assertEquals(1, storedZips().size());
    }

    @Test
    void anOrderThatIsNotInProgressOrIsACdTakesNoFiles() throws IOException {
        byte[] content = zipBytes("a.txt");

        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        orders.release(order.getId(), fresh().getVersion());
        assertThrows(InvalidWorkflowTransitionException.class, () -> upload(OrderFileKind.RAW, "a.zip", content), "released: claim first");

        as("bms-one", "GROUP_BMS");
        PatientOrderEntity cd = orders.create(new NewOrder(caseId, OrderType.CD, null, "Somewhere"));

        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        orders.claim(cd.getId(), orderRepository.findById(cd.getId()).orElseThrow().getVersion());

        assertThrows(InvalidWorkflowTransitionException.class,
                () -> files.uploadZip(cd.getId(), OrderFileKind.RAW, "a.zip", new ByteArrayInputStream(content)));
        assertEquals(List.of(), storedZips(), "nothing was written");
    }

    @Test
    void somethingThatIsNotAZipIsRefusedAndNothingIsKept() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> upload(OrderFileKind.RAW, "report.pdf", zipBytes("a.txt")), "wrong extension");
        assertThrows(IllegalArgumentException.class, () -> upload(OrderFileKind.RAW, "fake.zip", "plain text".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> upload(OrderFileKind.RAW, "empty.zip", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> upload(null, "a.zip", zipBytes("a.txt")));
        assertThrows(IllegalArgumentException.class, () -> upload(OrderFileKind.RAW, " ", zipBytes("a.txt")));

        assertEquals(List.of(), storedZips(), "no rejected upload leaves a file or a partial file behind");
        assertEquals(0, orderFiles.count());
        assertEquals(0, patientFiles.count());
    }

    @Test
    void anArchiveWithAnUnsafeEntryNameOrTooManyEntriesIsRefused() throws IOException {
        assertThrows(IllegalArgumentException.class, () -> upload(OrderFileKind.RAW, "evil.zip", zipBytes("ok.txt", "../escape.txt")));

        String[] many = new String[51];

        for (int i = 0; i < many.length; i++) {
            many[i] = "f" + i + ".txt";
        }

        assertThrows(IllegalArgumentException.class, () -> upload(OrderFileKind.RAW, "many.zip", zipBytes(many)));
        assertEquals(List.of(), storedZips());
    }

    @Test
    void theSizeLimitIsAppliedToTheBytesActuallyReceivedNotToTheContent() throws IOException {
        // a perfectly valid archive (it passes every other check) that is simply bigger than the 1 MB limit
        byte[] incompressible = new byte[1_300_000];
        new java.util.Random(42).nextBytes(incompressible);

        ByteArrayOutputStream bytes = new ByteArrayOutputStream();

        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("big.bin"));
            zip.write(incompressible);
            zip.closeEntry();
        }

        assertTrue(bytes.size() > 1024 * 1024);

        IllegalArgumentException refused = assertThrows(IllegalArgumentException.class,
                () -> files.uploadZip(order.getId(), OrderFileKind.RAW, "big.zip", new ByteArrayInputStream(bytes.toByteArray())));

        assertTrue(refused.getMessage().contains("maximum allowed size"), refused.getMessage());
        assertEquals(List.of(), storedZips(), "the partial file was deleted");

        // the same archive is fine when it is under the limit, so it was the size and nothing else
        byte[] small = zipBytes("small.txt");
        assertEquals(OrderFileKind.RAW, upload(OrderFileKind.RAW, "small.zip", small).getKind());
    }

    @Test
    void anUnknownLengthStreamThatNeverEndsIsCutOffAtTheLimit() throws IOException {
        InputStream endless = new InputStream() {
            private long sent;

            @Override
            public int read() {
                sent++;

                return sent < 50_000_000 ? 'P' : -1;
            }
        };

        assertThrows(IllegalArgumentException.class, () -> files.uploadZip(order.getId(), OrderFileKind.RAW, "endless.zip", endless));
        assertEquals(List.of(), storedZips());
    }

    @Test
    void aFourthFileOfOneKindIsRefusedAndItsStoredCopyIsDeleted() throws IOException {
        for (int i = 0; i < OrderFileService.MAX_FILES_PER_KIND; i++) {
            upload(OrderFileKind.RAW, "raw" + i + ".zip", zipBytes("a" + i + ".txt"));
        }

        assertThrows(InvalidWorkflowTransitionException.class, () -> upload(OrderFileKind.RAW, "raw-extra.zip", zipBytes("x.txt")));
        assertEquals(OrderFileService.MAX_FILES_PER_KIND, storedZips().size(), "the refused upload left no file");
        assertEquals(OrderFileService.MAX_FILES_PER_KIND, patientFiles.count());

        upload(OrderFileKind.PROCESSED, "processed.zip", zipBytes("p.txt")); // the other kind has its own allowance
    }

    @Test
    void aPatientPendingDeletionTakesNoUploads() throws IOException {
        var record = cases.findById(caseId).orElseThrow();
        record.setDeletionStatus(com.bms.processing.entity.CaseRecordEntity.DELETION_PENDING);
        cases.save(record);

        assertThrows(InvalidWorkflowTransitionException.class, () -> upload(OrderFileKind.RAW, "a.zip", zipBytes("a.txt")));
        assertEquals(List.of(), storedZips());
    }

    // ------------------------------------------------------------ removing

    @Test
    void removingAFileTakesItOffTheOrderAndDeletesTheStoredCopy() throws IOException {
        PatientOrderFileEntity link = upload(OrderFileKind.RAW, "raw.zip", zipBytes("a.txt"));

        assertEquals(1, storedZips().size());

        files.removeFile(link.getId());

        assertEquals(0, orderFiles.count());
        assertEquals(0, patientFiles.count());
        assertEquals(List.of(), storedZips(), "the cleanup queue removed the stored file");
        assertTrue(history.findByOrderIdOrderByCreatedAtAscIdAsc(order.getId()).stream().anyMatch(e -> e.getEventType().equals("FILE_REMOVED")));
    }

    @Test
    void aFileCannotBeRemovedOnceTheOrderWasHandedOverOrByAnotherUser() throws IOException {
        PatientOrderFileEntity raw = upload(OrderFileKind.RAW, "raw.zip", zipBytes("a.txt"));
        PatientOrderFileEntity processed = upload(OrderFileKind.PROCESSED, "processed.zip", zipBytes("b.txt"));

        as("prism-two", "ROLE_USER", "GROUP_PRISM");
        assertThrows(InvalidWorkflowTransitionException.class, () -> files.removeFile(raw.getId()));

        as("bms-one", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> files.removeFile(raw.getId()));

        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        orders.submitToBms(order.getId(), fresh().getVersion());

        assertThrows(InvalidWorkflowTransitionException.class, () -> files.removeFile(processed.getId()), "handed over: the files are final");
        assertEquals(2, storedZips().size());
    }

    // ------------------------------------------------------------ downloading

    private PatientFileEntity ordinaryFile() {
        PatientFileEntity f = new PatientFileEntity();

        f.setCaseRecordId(caseId);
        f.setFileName("report.pdf");
        f.setOriginalFileName("report.pdf");
        f.setFileType("PDF");
        f.setSource("Manual Upload");
        f.setStoragePath(root.resolve("report.pdf").toString());

        return patientFiles.save(f);
    }

    @Test
    void aFileThatBelongsToNoOrderIsLeftToTheExistingRules() {
        as("viewer", "ROLE_VIEWER");

        assertFalse(files.checkDownload(ordinaryFile().getId()));
        assertFalse(files.isOrderFile(ordinaryFile().getId()));
        assertEquals(0, audit.findAll().stream().filter(e -> e.getEventType().equals("ORDER_FILE_DOWNLOADED")).count());
    }

    @Test
    void whilePrismPreparesTheOrderOnlyPrismAndAdministratorsMayDownloadItsFiles() throws IOException {
        Long fileId = upload(OrderFileKind.RAW, "raw.zip", zipBytes("a.txt")).getPatientFileId();

        as("bms-one", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> files.checkDownload(fileId), "not ready yet");

        as("prism-two", "ROLE_USER", "GROUP_PRISM");
        assertTrue(files.checkDownload(fileId));

        as("boss", "ROLE_ADMIN");
        assertTrue(files.checkDownload(fileId));

        as("sysadmin", "ROLE_SYSTEM_ADMIN");
        assertThrows(AccessDeniedException.class, () -> files.checkDownload(fileId), "no patient data for a system administrator");
    }

    @Test
    void onceHandedOverBmsMayDownloadAndEveryDownloadIsAuditedWithoutTheFileName() throws IOException {
        Long fileId = upload(OrderFileKind.RAW, "Jones-raw.zip", zipBytes("a.txt")).getPatientFileId();
        upload(OrderFileKind.PROCESSED, "processed.zip", zipBytes("b.txt"));

        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        orders.submitToBms(order.getId(), fresh().getVersion());

        as("bms-one", "GROUP_BMS");
        assertTrue(files.checkDownload(fileId));
        assertTrue(files.checkDownload(fileId));

        var downloads = audit.findAll().stream().filter(e -> e.getEventType().equals("ORDER_FILE_DOWNLOADED")).toList();

        assertEquals(2, downloads.size());
        assertTrue(downloads.get(0).getMessage().contains("Order #" + order.getId()));
        assertFalse(downloads.get(0).getMessage().contains("Jones"));
        assertEquals("bms-one", downloads.get(0).getCreatedBy());
    }

    @Test
    void aCancelledOrderOrAPurgedFileCannotBeDownloaded() throws IOException {
        Long fileId = upload(OrderFileKind.RAW, "raw.zip", zipBytes("a.txt")).getPatientFileId();
        upload(OrderFileKind.PROCESSED, "processed.zip", zipBytes("b.txt"));

        as("prism-one", "ROLE_USER", "GROUP_PRISM");
        orders.submitToBms(order.getId(), fresh().getVersion());

        PatientOrderFileEntity link = orderFiles.findByOrderIdOrderByUploadedAtAscIdAsc(order.getId()).get(0);
        link.setPurgedAt(Instant.parse("2026-11-30T00:00:00Z"));
        orderFiles.save(link);

        as("bms-one", "GROUP_BMS");
        assertThrows(AccessDeniedException.class, () -> files.checkDownload(fileId), "removed under the retention policy");

        link.setPurgedAt(null);
        orderFiles.save(link);
        assertTrue(files.checkDownload(fileId));

        orders.cancel(order.getId(), fresh().getVersion(), "no longer needed");

        assertEquals(OrderStatus.CANCELLED, fresh().getStatus());
        assertThrows(AccessDeniedException.class, () -> files.checkDownload(fileId), "a cancelled order is not deliverable");
    }

    @Test
    void theSharesOfAnOrderAreThoseThatIncludeItsFiles() throws IOException {
        upload(OrderFileKind.RAW, "raw.zip", zipBytes("a.txt"));

        as("viewer", "ROLE_VIEWER");

        assertEquals(List.of(), files.sharesOf(order.getId()));
        assertEquals(1, files.availableFiles(order.getId()).size());
    }
}
