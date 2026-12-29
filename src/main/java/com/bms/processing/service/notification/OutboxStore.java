package com.bms.processing.service.notification;

import com.bms.processing.entity.EmailDeliveryAttemptEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.repository.EmailDeliveryAttemptRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * The database side of sending: claiming rows, recording the outcome, releasing rows abandoned by a crash. Each method
 * is its own short transaction, so no database lock is ever held while an email is being sent.
 */
@Component
public class OutboxStore {

    /** Minutes to wait after the Nth failed attempt (index = attempts - 1; the last value repeats). */
    static final int[] BACKOFF_MINUTES = {1, 2, 5, 15, 30, 60, 120, 240};

    /** What the dispatcher needs to send one claimed email. */
    public record Claimed(Long id, List<String> to, List<String> cc, String subject, String body, int attempt) {
    }

    private final EmailOutboxRepository outbox;
    private final EmailDeliveryAttemptRepository attemptLog;
    private final Clock clock;

    public OutboxStore(EmailOutboxRepository outbox, EmailDeliveryAttemptRepository attemptLog, Clock clock) {
        this.outbox = outbox;
        this.attemptLog = attemptLog;
        this.clock = clock;
    }

    /** Takes up to {@code batch} due rows (locked against other dispatchers) and marks them SENDING. */
    @Transactional
    public List<Claimed> claim(int batch) {
        Instant now = clock.instant();
        List<Claimed> claimed = new ArrayList<>();

        for (EmailOutboxEntity row : outbox.lockDue(now, PageRequest.of(0, batch))) {
            row.setStatus(EmailOutboxStatus.SENDING);
            row.setClaimedAt(now);
            row.setAttempts(row.getAttempts() + 1);

            claimed.add(new Claimed(row.getId(), split(row.getToAddresses()), split(row.getCcAddresses()),
                    row.getSubject(), row.getBody(), row.getAttempts()));
        }

        return claimed;
    }

    @Transactional
    public void markSent(Long id) {
        outbox.findById(id).ifPresent(row -> {
            row.setStatus(EmailOutboxStatus.SENT);
            row.setSentAt(clock.instant());
            row.setLastErrorType(null);
            row.setClaimedAt(null);
            // 10182026 every try is recorded: when, and how it ended
            attemptLog.save(new EmailDeliveryAttemptEntity(id, row.getAttempts(), clock.instant(), EmailDeliveryAttemptEntity.SENT, null));
        });
    }

    /** @return true when this was the last allowed attempt and the row is now FAILED */
    @Transactional
    public boolean markFailed(Long id, String errorType, int maxAttempts) {
        EmailOutboxEntity row = outbox.findById(id).orElse(null);

        if (row == null) {
            return false;
        }

        row.setLastErrorType(errorType == null ? null : errorType.length() > 200 ? errorType.substring(0, 200) : errorType);
        row.setClaimedAt(null);
        attemptLog.save(new EmailDeliveryAttemptEntity(id, row.getAttempts(), clock.instant(), EmailDeliveryAttemptEntity.FAILED, row.getLastErrorType()));

        if (row.getAttempts() >= maxAttempts) {
            row.setStatus(EmailOutboxStatus.FAILED);
            return true;
        }

        row.setStatus(EmailOutboxStatus.PENDING);
        row.setNextAttemptAt(clock.instant().plus(delayAfter(row.getAttempts())));

        return false;
    }

    /** A row stuck in SENDING (the application stopped mid-send) goes back to PENDING so it is not lost. */
    @Transactional
    public int releaseStuck(Duration olderThan) {
        List<EmailOutboxEntity> stuck = outbox.findByStatusAndClaimedAtBefore(EmailOutboxStatus.SENDING, clock.instant().minus(olderThan));

        for (EmailOutboxEntity row : stuck) {
            row.setStatus(EmailOutboxStatus.PENDING);
            row.setClaimedAt(null);
            row.setNextAttemptAt(clock.instant());
        }

        return stuck.size();
    }

    static Duration delayAfter(int attempts) {
        int index = Math.min(Math.max(attempts, 1), BACKOFF_MINUTES.length) - 1;

        return Duration.ofMinutes(BACKOFF_MINUTES[index]);
    }

    private static List<String> split(String csv) {
        if (csv == null || csv.isBlank()) {
            return List.of();
        }

        return java.util.Arrays.stream(csv.split(",")).map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
}
