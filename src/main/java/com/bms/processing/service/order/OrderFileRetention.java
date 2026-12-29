package com.bms.processing.service.order;

import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderEventEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.repository.PatientOrderEventRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.FileCleanupService;
import com.bms.processing.service.JobRunRecorder;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Retention for the ZIP files of finished orders. A ZIP is a full copy of a patient's data handed over for one purpose, so
 * it is not kept for ever: {@code prism.orders.zip-retention-days} (default 30, counted from completion or cancellation;
 * 0 switches the removal off) after which the files are removed and the links revoked.
 *
 * For each expired order, in ONE transaction: the secure shares that include its files are revoked and the files taken
 * out of them, the patient-file rows are deleted, the removal of the stored files is queued (and run after the commit,
 * with the existing retry queue), the links are kept and marked purged, and the history and audit say so. The order
 * itself and its history stay. A patient under legal hold is skipped (the order is looked at again at the next run), and a
 * patient pending permanent deletion is handled by the deletion service.
 *
 * Nothing here is reachable from the UI. The summary stored for the job run holds counts only.
 */
@Component
public class OrderFileRetention {

    public static final String JOB_NAME = "order-file-retention";

    private final PatientOrderRepository orders;
    private final PatientOrderFileRepository orderFiles;
    private final PatientOrderEventRepository history;
    private final PatientFileRepository patientFiles;
    private final CaseSecureShareRepository shares;
    private final CaseRecordRepository cases;
    private final OrderShareRevoker shareRevoker;
    private final FileCleanupService fileCleanup;
    private final AuditEventService audit;
    private final JobRunRecorder recorder;
    private final TransactionTemplate tx;
    private final Clock clock;
    private final long retentionDays;

    public OrderFileRetention(
            PatientOrderRepository orders,
            PatientOrderFileRepository orderFiles,
            PatientOrderEventRepository history,
            PatientFileRepository patientFiles,
            CaseSecureShareRepository shares,
            CaseRecordRepository cases,
            OrderShareRevoker shareRevoker,
            FileCleanupService fileCleanup,
            AuditEventService audit,
            JobRunRecorder recorder,
            PlatformTransactionManager transactionManager,
            Clock clock,
            @Value("${prism.orders.zip-retention-days:30}") long retentionDays
    ) {
        this.orders = orders;
        this.orderFiles = orderFiles;
        this.history = history;
        this.patientFiles = patientFiles;
        this.shares = shares;
        this.cases = cases;
        this.shareRevoker = shareRevoker;
        this.fileCleanup = fileCleanup;
        this.audit = audit;
        this.recorder = recorder;
        this.tx = new TransactionTemplate(transactionManager);
        this.clock = clock;
        this.retentionDays = retentionDays;
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofHours(1));
    }

    @Scheduled(fixedDelayString = "${prism.orders.retention-check-seconds:3600}", initialDelayString = "300", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, this::removeExpired);
    }

    String removeExpired() {
        if (retentionDays <= 0) {
            return "retention off";
        }

        Instant cutoff = clock.instant().minus(Duration.ofDays(retentionDays));
        int removed = 0;
        int held = 0;

        for (PatientOrderEntity order : orders.findFinishedBefore(cutoff)) {
            if (orderFiles.findByOrderIdAndPurgedAtIsNull(order.getId()).isEmpty()) {
                continue;
            }

            if (cases.findById(order.getCaseRecordId()).map(c -> c.isLegalHold()).orElse(false)) {
                held++;
                continue;
            }

            removed += removeFilesOf(order.getId());
        }

        return removed + " file(s) removed, " + held + " order(s) on legal hold";
    }

    /** Removes the files of one order now; returns how many. Safe to call twice. */
    public int removeFilesOf(Long orderId) {
        List<Long> cleanupTasks = new ArrayList<>();
        Integer count = tx.execute(status -> {
            PatientOrderEntity order = orders.findByIdForUpdate(orderId).orElse(null);

            if (order == null) {
                return 0;
            }

            List<PatientOrderFileEntity> links = orderFiles.findByOrderIdAndPurgedAtIsNull(orderId);

            if (links.isEmpty()) {
                return 0;
            }

            shareRevoker.revokeSharesOf(orderId, order.getCaseRecordId(), "SYSTEM");

            List<Long> fileIds = links.stream().map(PatientOrderFileEntity::getPatientFileId).toList();
            List<PatientFileEntity> files = patientFiles.findAllById(fileIds);

            // a revoked share keeps its record but no longer points at a file that is gone
            shares.findByFileIds(fileIds).forEach(share -> {
                share.getFiles().removeAll(files);
                shares.save(share);
            });
            shares.flush();

            cleanupTasks.addAll(fileCleanup.enqueue(order.getCaseRecordId(), files.stream().map(PatientFileEntity::getStoragePath).toList()));
            patientFiles.deleteAll(files);

            Instant now = clock.instant();

            links.forEach(link -> link.setPurgedAt(now));
            orderFiles.saveAll(links);

            PatientOrderEventEntity event = new PatientOrderEventEntity();

            event.setOrderId(orderId);
            event.setEventType("FILES_REMOVED");
            event.setActor("SYSTEM");
            event.setNote("retention");
            event.setCreatedAt(now);
            history.save(event);

            audit.logEvent(order.getCaseRecordId(), "ORDER_FILES_REMOVED", "Order #" + orderId + " ZIP files removed under the retention policy",
                    null, null, "SYSTEM", false);

            return links.size();
        });

        if (!cleanupTasks.isEmpty()) {
            fileCleanup.processTasks(cleanupTasks);
        }

        return count == null ? 0 : count;
    }
}
