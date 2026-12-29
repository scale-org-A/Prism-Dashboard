package com.bms.processing.service;

import com.bms.processing.entity.FileCleanupTaskEntity;
import com.bms.processing.repository.FileCleanupTaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

import java.io.IOException;
import java.nio.file.DirectoryNotEmptyException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;

/**
 * Removes local patient files after their database records are gone.
 *
 * Tasks are persisted by the caller inside the deleting transaction ({@link #enqueue}),
 * executed after commit ({@link #processTasks}), and retried by a scheduler if the
 * filesystem is unavailable. Only paths inside the configured storage root are ever deleted.
 *
 * Logging deliberately avoids file names and paths: stored names are random UUIDs, but the
 * task id is enough to find the row.
 */
@Service
public class FileCleanupService {

    private static final Logger log = LoggerFactory.getLogger(FileCleanupService.class);

    static final int MAX_ATTEMPTS = 10;

    private final FileCleanupTaskRepository repository;
    private final TransactionTemplate requiresNew;
    private final Clock clock;
    private final Path storageRoot;

    public FileCleanupService(
            FileCleanupTaskRepository repository,
            PlatformTransactionManager transactionManager,
            Clock clock,
            @Value("${prism.files.storage-path}") String storagePath
    ) {
        this.repository = repository;
        this.clock = clock;
        this.storageRoot = Path.of(storagePath).toAbsolutePath().normalize();

        this.requiresNew = new TransactionTemplate(transactionManager);
        this.requiresNew.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** Joins the caller's transaction so the tasks commit or roll back with the record deletion. */
    public List<Long> enqueue(Long caseRecordId, Collection<String> storagePaths) {
        List<Long> ids = new ArrayList<>();

        for (String storagePath : storagePaths) {
            if (storagePath == null || storagePath.isBlank()) {
                continue;
            }

            FileCleanupTaskEntity task = new FileCleanupTaskEntity();
            task.setStoragePath(storagePath);
            task.setCaseRecordId(caseRecordId);
            task.setNextAttemptAt(now());

            ids.add(repository.save(task).getId());
        }

        return ids;
    }

    /** Each task runs in its own transaction so one failure cannot roll back the others. */
    public void processTasks(Collection<Long> taskIds) {
        for (Long id : taskIds) {
            try {
                requiresNew.executeWithoutResult(status -> processTask(id));
            } catch (RuntimeException ex) {
                log.error("File cleanup task {} could not be processed: {}", id, ex.getClass().getSimpleName());
            }
        }
    }

    @Scheduled(
            fixedDelayString = "${prism.files.cleanup-interval-ms:60000}",
            initialDelayString = "${prism.files.cleanup-initial-delay-ms:30000}"
    )
    public void processDue() {
        List<Long> due = repository
                .findTop100ByStatusAndNextAttemptAtLessThanEqualOrderByIdAsc(
                        FileCleanupTaskEntity.PENDING,
                        now()
                )
                .stream()
                .map(FileCleanupTaskEntity::getId)
                .toList();

        if (!due.isEmpty()) {
            processTasks(due);
        }
    }

    public long countFailed() {
        return repository.countByStatus(FileCleanupTaskEntity.FAILED);
    }

    public long countPending() {
        return repository.countByStatus(FileCleanupTaskEntity.PENDING);
    }

    /** Administrator action after fixing whatever made tasks fail (permissions, locked volume, ...). */
    public int requeueFailed() {
        return requiresNew.execute(status -> {
            List<FileCleanupTaskEntity> failed =
                    repository.findByStatusOrderByIdAsc(FileCleanupTaskEntity.FAILED);

            for (FileCleanupTaskEntity task : failed) {
                task.setStatus(FileCleanupTaskEntity.PENDING);
                task.setAttempts(0);
                task.setNextAttemptAt(now());
                repository.save(task);
            }

            return failed.size();
        });
    }

    private void processTask(Long id) {
        FileCleanupTaskEntity task = repository.findById(id).orElse(null);

        if (task == null || !FileCleanupTaskEntity.PENDING.equals(task.getStatus())) {
            return;
        }

        Path target = Path.of(task.getStoragePath()).toAbsolutePath().normalize();

        if (!target.startsWith(storageRoot) || target.equals(storageRoot)) {
            // A tampered or legacy row pointing outside the storage root is never deleted.
            task.setStatus(FileCleanupTaskEntity.FAILED);
            task.setLastError("Path is outside the configured storage root; not deleted.");
            repository.save(task);
            log.warn("File cleanup task {} rejected: path outside storage root", id);
            return;
        }

        try {
            Files.deleteIfExists(target);
            removeEmptyCaseDirectory(target.getParent());

            task.setStatus(FileCleanupTaskEntity.DONE);
            task.setCompletedAt(now());
            task.setLastError(null);

        } catch (IOException | RuntimeException ex) {
            int attempts = task.getAttempts() + 1;

            task.setAttempts(attempts);
            task.setLastError(ex.getClass().getSimpleName());

            if (attempts >= MAX_ATTEMPTS) {
                task.setStatus(FileCleanupTaskEntity.FAILED);
                log.error("File cleanup task {} failed permanently after {} attempts ({})",
                        id, attempts, ex.getClass().getSimpleName());
            } else {
                long backoffMinutes = Math.min(60L, 1L << Math.min(attempts, 6));
                task.setNextAttemptAt(now().plusMinutes(backoffMinutes));
                log.warn("File cleanup task {} failed (attempt {}): {}",
                        id, attempts, ex.getClass().getSimpleName());
            }
        }

        repository.save(task);
    }

    /** patient-files/&lt;caseId&gt; directories are removed once empty; anything else is left alone. */
    private void removeEmptyCaseDirectory(Path directory) {
        if (directory == null) {
            return;
        }

        Path caseFilesRoot = storageRoot.resolve("patient-files");

        if (!directory.startsWith(caseFilesRoot) || directory.equals(caseFilesRoot)) {
            return;
        }

        try {
            Files.deleteIfExists(directory);
        } catch (DirectoryNotEmptyException ignored) {
            // other files for this case are still queued
        } catch (IOException ex) {
            log.debug("Could not remove directory: {}", ex.getClass().getSimpleName());
        }
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }
}
