package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.DomainEvents.CaseCreated;
import com.bms.processing.service.DomainEvents.CaseStatusChanged;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

/**
 * Turns the main workflow moments of a case into notifications that automation rules can subscribe to: the case was created,
 * its images were received, processing started, it was processed, it was completed.
 *
 * These notifications have no audience of their own (see DefaultRoutes): unless an enabled rule names recipients for the event
 * nothing is stored, so an installation with no rules sees no change. Handled AFTER_COMMIT, so a change that was rolled back
 * is never announced, and isolated: a problem here is logged by exception type and never affects the work that raised the event.
 * The dedupe key names the case, the moment and the new status, so a redelivered event is published once and a case that goes
 * back and forth is announced each time it really moves.
 */
@Component
public class CaseLifecycleNotifications {

    private static final Logger log = LoggerFactory.getLogger(CaseLifecycleNotifications.class);

    private final NotificationPublisher publisher;
    private final CaseRecordRepository cases;
    private final CaseAssignmentRepository assignments;
    private final Clock clock;

    public CaseLifecycleNotifications(NotificationPublisher publisher, CaseRecordRepository cases, CaseAssignmentRepository assignments, Clock clock) {
        this.publisher = publisher;
        this.cases = cases;
        this.assignments = assignments;
        this.clock = clock;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCreated(CaseCreated event) {
        announce(event.caseId(), NotificationCategory.PATIENT_CREATED, "A new patient case was created", "CASE:" + event.caseId() + ":CREATED");
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onStatusChanged(CaseStatusChanged event) {
        NotificationCategory category = categoryFor(event.to());

        if (category != null) {
            announce(event.caseId(), category, title(category), "CASE:" + event.caseId() + ":" + event.to() + ":" + stamp(event.at()));
        }
    }

    /** The notification a move into a status raises, or null when that move is not announced. */
    static NotificationCategory categoryFor(PatientStatus to) {
        return switch (to) {
            case ACQUIRED -> NotificationCategory.IMAGES_RECEIVED;
            case PROCESSING -> NotificationCategory.PROCESSING_STARTED;
            case PROCESSED -> NotificationCategory.CASE_PROCESSED;
            case COMPLETED -> NotificationCategory.CASE_COMPLETED;
            default -> null;
        };
    }

    private static String title(NotificationCategory category) {
        return switch (category) {
            case IMAGES_RECEIVED -> "A case's images were received";
            case PROCESSING_STARTED -> "A case started processing";
            case CASE_PROCESSED -> "A case was processed";
            default -> "A case was completed";
        };
    }

    private long stamp(Instant at) {
        return (at == null ? clock.instant() : at).toEpochMilli();
    }

    private void announce(Long caseId, NotificationCategory category, String title, String key) {
        try {
            Optional<CaseRecordEntity> found = cases.findById(caseId);
            String site = found.map(CaseRecordEntity::getSiteName).orElse(null);
            String owner = assignments.findByCaseRecordId(caseId).map(CaseAssignmentEntity::getOwnerUserId).orElse(null);

            publisher.publish(NotificationRequest.of(category, key)
                    .withText(title, "Open the dashboard to see the case.")
                    .withCase(caseId, site, owner));
        } catch (RuntimeException ex) {
            log.warn("Notification for a case moment failed: {}", ex.getClass().getSimpleName());
        }
    }
}
