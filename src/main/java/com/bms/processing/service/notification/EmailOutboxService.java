package com.bms.processing.service.notification;

import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.repository.EmailOutboxRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Optional;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Puts an email in the durable outbox. Nothing here sends anything: {@link OutboxDispatcher} does, later and with
 * retries, so a failed or slow SMTP server never delays or breaks the work that wanted to send the email.
 *
 * Internal component (no user context). The subject is checked against patient data: callers must pass generic text, and
 * {@link SubjectPhiGuard} removes patient values from legacy template subjects.
 */
@Service
public class EmailOutboxService {

    private static final Pattern ADDRESS = Pattern.compile("^[^@\\s,;]+@[^@\\s,;]+\\.[^@\\s,;]+$");
    static final int MAX_SUBJECT = 255;

    private final EmailOutboxRepository outbox;
    private final Clock clock;

    public EmailOutboxService(EmailOutboxRepository outbox, Clock clock) {
        this.outbox = outbox;
        this.clock = clock;
    }

    /**
     * @param dedupeKey when not null, a second call with the same key is ignored (returns empty)
     * @return the id of the queued row, or empty if there was nobody valid to send to or it was a duplicate
     */
    @Transactional
    public Optional<Long> enqueue(List<String> to, List<String> cc, String subject, String body, Long notificationId, String dedupeKey) {
        return enqueue(to, cc, subject, body, notificationId, dedupeKey, null);
    }

    /** As above, for an email queued by an automation rule (the rule is recorded for the delivery history). */
    @Transactional
    public Optional<Long> enqueue(List<String> to, List<String> cc, String subject, String body, Long notificationId, String dedupeKey,
                                  Long ruleId) {
        List<String> recipients = clean(to);

        if (recipients.isEmpty()) {
            return Optional.empty();
        }

        if (dedupeKey != null && outbox.existsByDedupeKey(dedupeKey)) {
            return Optional.empty();
        }

        EmailOutboxEntity row = new EmailOutboxEntity();
        row.setNotificationId(notificationId);
        row.setToAddresses(String.join(",", recipients));
        row.setCcAddresses(cc == null || clean(cc).isEmpty() ? null : String.join(",", clean(cc)));
        row.setSubject(truncate(subject == null || subject.isBlank() ? "Prism notification" : subject.replaceAll("[\\r\\n]+", " ").trim(), MAX_SUBJECT));
        row.setBody(body == null ? "" : body);
        row.setStatus(EmailOutboxStatus.PENDING);
        row.setNextAttemptAt(clock.instant());
        row.setCreatedAt(clock.instant());
        row.setDedupeKey(dedupeKey);
        row.setRuleId(ruleId);

        return Optional.of(outbox.save(row).getId());
    }

    static List<String> clean(List<String> addresses) {
        if (addresses == null) {
            return List.of();
        }

        return addresses.stream()
                .filter(a -> a != null && !a.isBlank())
                .map(String::trim)
                .filter(a -> ADDRESS.matcher(a).matches())
                .distinct()
                .collect(Collectors.toList());
    }

    private static String truncate(String value, int max) {
        return value.length() <= max ? value : value.substring(0, max);
    }
}
