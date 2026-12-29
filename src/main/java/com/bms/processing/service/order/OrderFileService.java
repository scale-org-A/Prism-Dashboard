package com.bms.processing.service.order;

import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderEventEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.repository.PatientOrderEventRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.FileCleanupService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.UploadedFileValidator;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.time.Clock;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The ZIP files of a download-links order. They are ordinary patient files in the existing secure storage (the same folder,
 * the same table, the same removal queue) plus a link that says which order and which kind they belong to.
 *
 * <b>Upload.</b> The bytes are streamed to a temporary file in the patient's folder with the size limit applied to what is
 * actually received, checked (signature and entry list, see {@link OrderZipInspector}; never extracted), and moved into
 * place atomically under a generated name. Only then does a short transaction lock the order, check again that it is
 * still the holder's to change, and save the patient file, the link and the history together. If that transaction fails
 * the stored file is deleted again; if the process dies in between, the generated name is unreachable (no row points at
 * it) and the folder is not served anywhere.
 *
 * <b>Download.</b> There is no public URL: the existing download endpoint asks {@link #checkDownload} first, which
 * applies the order's rules and writes an audit line.
 */
@Service
public class OrderFileService {

    /** More than this per kind is almost certainly a mistake; split archives are not supported. */
    public static final int MAX_FILES_PER_KIND = 3;

    private final PatientOrderRepository orders;
    private final PatientOrderFileRepository orderFiles;
    private final PatientOrderEventRepository history;
    private final PatientFileRepository patientFiles;
    private final CaseSecureShareRepository shares;
    private final PatientOrderService orderService;
    private final CaseRecordService caseRecordService;
    private final FileCleanupService fileCleanup;
    private final CurrentUserService currentUser;
    private final AuditEventService audit;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final Path storageRoot;
    private final long maxZipBytes;
    private final OrderZipInspector.Limits zipLimits;

    public OrderFileService(
            PatientOrderRepository orders,
            PatientOrderFileRepository orderFiles,
            PatientOrderEventRepository history,
            PatientFileRepository patientFiles,
            CaseSecureShareRepository shares,
            PatientOrderService orderService,
            CaseRecordService caseRecordService,
            FileCleanupService fileCleanup,
            CurrentUserService currentUser,
            AuditEventService audit,
            PlatformTransactionManager transactionManager,
            Clock clock,
            @Value("${prism.files.storage-path}") String storagePath,
            @Value("${prism.orders.max-zip-size-mb:2048}") long maxZipSizeMb,
            @Value("${prism.orders.max-zip-entries:100000}") int maxEntries,
            @Value("${prism.orders.max-zip-uncompressed-mb:51200}") long maxUncompressedMb
    ) {
        this.orders = orders;
        this.orderFiles = orderFiles;
        this.history = history;
        this.patientFiles = patientFiles;
        this.shares = shares;
        this.orderService = orderService;
        this.caseRecordService = caseRecordService;
        this.fileCleanup = fileCleanup;
        this.currentUser = currentUser;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.storageRoot = Path.of(storagePath).toAbsolutePath().normalize();
        this.maxZipBytes = maxZipSizeMb * 1024L * 1024L;
        this.zipLimits = new OrderZipInspector.Limits(maxEntries, maxUncompressedMb * 1024L * 1024L);
    }

    /** The size limit the upload dialog shows and enforces on the client; the server enforces it again on the bytes received. */
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public long getMaxZipBytes() {
        return maxZipBytes;
    }

    // ------------------------------------------------------------------ upload

    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public PatientOrderFileEntity uploadZip(Long orderId, OrderFileKind kind, String originalFilename, InputStream content) throws IOException {
        if (kind == null) {
            throw new IllegalArgumentException("Choose whether this is the raw or the processed ZIP.");
        }

        if (content == null) {
            throw new IllegalArgumentException("A file is required.");
        }

        if (originalFilename == null || originalFilename.isBlank()) {
            throw new IllegalArgumentException("The file needs a name.");
        }

        String displayName = UploadedFileValidator.cleanDisplayName(originalFilename);

        if (!"zip".equalsIgnoreCase(UploadedFileValidator.extensionOf(displayName))) {
            throw new IllegalArgumentException("Only .zip files can be uploaded to an order.");
        }

        // reject early, before gigabytes are written, for a patient or order that cannot take files now
        PatientOrderEntity before = orders.findById(orderId).orElseThrow(() -> new InvalidWorkflowTransitionException("Order not found."));

        caseRecordService.requireActiveCase(before.getCaseRecordId());
        orderService.requireUploadAllowed(before);

        Path folder = storageRoot.resolve("patient-files").resolve(before.getCaseRecordId().toString()).normalize();

        if (!folder.startsWith(storageRoot)) {
            throw new IllegalStateException("Invalid storage location.");
        }

        Files.createDirectories(folder);

        Path partial = Files.createTempFile(folder, "order-", ".part");
        Path target = folder.resolve(UUID.randomUUID() + ".zip");
        long written;

        try {
            written = copyWithLimit(content, partial);

            if (written == 0) {
                throw new IllegalArgumentException("File is empty.");
            }

            OrderZipInspector.inspect(partial, zipLimits);

            Files.move(partial, target, StandardCopyOption.ATOMIC_MOVE);
        } catch (IOException | RuntimeException ex) {
            Files.deleteIfExists(partial);
            Files.deleteIfExists(target);
            throw ex;
        }

        try {
            return tx.execute(status -> link(orderId, kind, displayName, written, target));
        } catch (RuntimeException ex) {
            // no row means no way to find the file again, so do not keep it
            Files.deleteIfExists(target);
            throw ex;
        }
    }

    private PatientOrderFileEntity link(Long orderId, OrderFileKind kind, String displayName, long size, Path target) {
        PatientOrderEntity order = orders.findByIdForUpdate(orderId).orElseThrow(() -> new InvalidWorkflowTransitionException("Order not found."));

        caseRecordService.requireActiveCase(order.getCaseRecordId());
        orderService.requireUploadAllowed(order);

        if (orderFiles.countByOrderIdAndKindAndPurgedAtIsNull(orderId, kind) >= MAX_FILES_PER_KIND) {
            throw new InvalidWorkflowTransitionException("This order already has " + MAX_FILES_PER_KIND + " " + kind.label().toLowerCase()
                    + " files. Remove one before adding another.");
        }

        PatientFileEntity file = new PatientFileEntity();

        file.setCaseRecordId(order.getCaseRecordId());
        file.setFileName(target.getFileName().toString());
        file.setOriginalFileName(displayName);
        file.setFileType("Archive");
        file.setSource("Order Upload");
        file.setFileDate(LocalDate.now(clock));
        file.setContentType("application/zip");
        file.setFileSize(size);
        file.setStoragePath(target.toString());
        file.setUploadedBy(currentUser.getUsername());

        PatientFileEntity savedFile = patientFiles.save(file);

        PatientOrderFileEntity link = new PatientOrderFileEntity();

        link.setOrderId(orderId);
        link.setPatientFileId(savedFile.getId());
        link.setKind(kind);
        link.setUploadedBy(currentUser.getUsername());
        link.setUploadedAt(clock.instant());

        PatientOrderFileEntity saved = orderFiles.save(link);

        record(orderId, "FILE_ADDED", kind.name());
        audit.logEvent(order.getCaseRecordId(), "ORDER_FILE_ADDED", "Order #" + orderId + " " + kind.label().toLowerCase() + " ZIP added",
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    /** Takes an uploaded file off the order while Prism is still preparing it. The stored file is removed after the commit. */
    @PreAuthorize("@access.canFulfilOrders(authentication)")
    public void removeFile(Long orderFileId) {
        List<Long> cleanupTasks = tx.execute(status -> {
            PatientOrderFileEntity link = orderFiles.findById(orderFileId).orElseThrow(() -> new InvalidWorkflowTransitionException("File not found."));
            PatientOrderEntity order = orders.findByIdForUpdate(link.getOrderId()).orElseThrow(() -> new InvalidWorkflowTransitionException("Order not found."));

            caseRecordService.requireActiveCase(order.getCaseRecordId());
            orderService.requireUploadAllowed(order);

            Optional<PatientFileEntity> file = patientFiles.findById(link.getPatientFileId());
            List<Long> ids = file.map(f -> fileCleanup.enqueue(order.getCaseRecordId(), List.of(f.getStoragePath()))).orElse(List.of());

            file.ifPresent(patientFiles::delete);
            orderFiles.delete(link);
            record(order.getId(), "FILE_REMOVED", link.getKind().name());
            audit.logEvent(order.getCaseRecordId(), "ORDER_FILE_REMOVED", "Order #" + order.getId() + " " + link.getKind().label().toLowerCase()
                    + " ZIP removed", null, null, currentUser.getUsername(), false);

            return ids;
        });

        if (cleanupTasks != null && !cleanupTasks.isEmpty()) {
            fileCleanup.processTasks(cleanupTasks);
        }
    }

    // ------------------------------------------------------------------ download and shares

    /**
     * Decides whether the signed-in person may download a patient file that belongs to an order, and records it. Files that
     * belong to no order are not this service's business (it returns false and the existing rules apply).
     *
     * @return true when the file is an order file and the download is allowed
     * @throws AccessDeniedException when it is an order file and the download is not allowed
     */
    @PreAuthorize("@access.canViewOrders(authentication)")
    public boolean checkDownload(Long patientFileId) {
        List<PatientOrderFileEntity> links = orderFiles.findByPatientFileIdIn(List.of(patientFileId));

        if (links.isEmpty()) {
            return false;
        }

        PatientOrderFileEntity link = links.get(0);
        PatientOrderEntity order = orders.findById(link.getOrderId()).orElseThrow(() -> new AccessDeniedException("Not available."));

        if (link.getPurgedAt() != null) {
            throw new AccessDeniedException("This file was removed under the retention policy.");
        }

        if (order.getStatus() == com.bms.processing.model.OrderStatus.CANCELLED) {
            throw new AccessDeniedException("This order was cancelled.");
        }

        // while Prism is still preparing the order only Prism sees the files; BMS gets them when the order is handed over
        if (!order.getStatus().isDeliverable() && !currentUser.isAdmin() && !currentUser.isPrism()) {
            throw new AccessDeniedException("The files are not ready yet.");
        }

        audit.logEvent(order.getCaseRecordId(), "ORDER_FILE_DOWNLOADED", "Order #" + order.getId() + " " + link.getKind().label().toLowerCase()
                + " ZIP downloaded", null, null, currentUser.getUsername(), false);

        return true;
    }

    /** Whether the patient file is a ZIP of some order (those are never shown inline). */
    @PreAuthorize("@access.canViewOrders(authentication)")
    public boolean isOrderFile(Long patientFileId) {
        return !orderFiles.findByPatientFileIdIn(List.of(patientFileId)).isEmpty();
    }

    /** The files of an order that can still be downloaded or shared (not removed by retention). */
    @PreAuthorize("@access.canViewOrders(authentication)")
    public List<PatientOrderFileEntity> availableFiles(Long orderId) {
        return orderFiles.findByOrderIdAndPurgedAtIsNull(orderId);
    }

    @PreAuthorize("@access.canViewOrders(authentication)")
    public Optional<PatientFileEntity> patientFile(Long patientFileId) {
        return patientFiles.findById(patientFileId);
    }

    /** The secure shares that include any file of the order. */
    @PreAuthorize("@access.canViewOrders(authentication)")
    public List<CaseSecureShareEntity> sharesOf(Long orderId) {
        List<Long> fileIds = orderFiles.findByOrderIdOrderByUploadedAtAscIdAsc(orderId).stream()
                .map(PatientOrderFileEntity::getPatientFileId)
                .toList();

        return fileIds.isEmpty() ? List.of() : shares.findByFileIds(fileIds);
    }

    // ------------------------------------------------------------------ helpers

    private void record(Long orderId, String type, String note) {
        PatientOrderEventEntity event = new PatientOrderEventEntity();

        event.setOrderId(orderId);
        event.setEventType(type);
        event.setActor(currentUser.getUsername());
        event.setActorUserId(currentUser.getActorId());
        event.setNote(note);
        event.setCreatedAt(clock.instant());
        history.save(event);
    }

    private long copyWithLimit(InputStream in, Path target) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;

        try (var out = Files.newOutputStream(target)) {
            int read;

            while ((read = in.read(buffer)) != -1) {
                total += read;

                if (total > maxZipBytes) {
                    throw new IllegalArgumentException("The ZIP exceeds the maximum allowed size.");
                }

                out.write(buffer, 0, read);
            }
        }

        return total;
    }
}
