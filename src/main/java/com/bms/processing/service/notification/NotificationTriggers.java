package com.bms.processing.service.notification;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.DomainEvents.CaseIssueCreated;
import com.bms.processing.service.DomainEvents.CaseIssueResolved;
import com.bms.processing.service.DomainEvents.SecureShareDeliveryFailed;
import com.bms.processing.service.VendorStatusChangedEvent;
import com.bms.processing.service.discovery.IncomingStudyEvent;
import com.bms.processing.service.task.TaskEvents.CaseAssigned;
import com.bms.processing.service.task.TaskEvents.DeadlineKind;
import com.bms.processing.service.task.TaskEvents.TaskAssigned;
import com.bms.processing.service.task.TaskEvents.TaskDeadline;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Optional;
import java.util.Set;

/**
 * Turns domain events into notifications. Every handler is isolated: a problem here is logged by exception type and
 * never affects the work that raised the event. All texts are generic; the event ids link to the details.
 *
 * Most events are handled AFTER_COMMIT, so a notification is never sent about a change that was rolled back. The share
 * delivery failure is the exception: it is raised while a transaction is rolling back and must still be recorded.
 */
@Component
public class NotificationTriggers {

    private static final Logger log = LoggerFactory.getLogger(NotificationTriggers.class);

    private final NotificationPublisher publisher;
    private final DiscoveredStudyRepository studies;
    private final DicomDiscoveryEndpointRepository endpoints;
    private final CaseTaskRepository tasks;
    private final CaseAssignmentRepository assignments;
    private final CaseRecordRepository cases;
    private final AppUserRepository users;
    private final com.bms.processing.repository.CaseIssueRepository issues;

    public NotificationTriggers(
            NotificationPublisher publisher,
            DiscoveredStudyRepository studies,
            DicomDiscoveryEndpointRepository endpoints,
            CaseTaskRepository tasks,
            CaseAssignmentRepository assignments,
            CaseRecordRepository cases,
            AppUserRepository users,
            com.bms.processing.repository.CaseIssueRepository issues
    ) {
        this.issues = issues;
        this.publisher = publisher;
        this.studies = studies;
        this.endpoints = endpoints;
        this.tasks = tasks;
        this.assignments = assignments;
        this.cases = cases;
        this.users = users;
    }

    // ------------------------------------------------------------------ incoming studies

    /** 10202026 Optional: which studies the BMS_CACHE relay reported (they are announced by the relay itself, once). */
    private com.bms.processing.repository.IntakeRelayArrivalRepository relayArrivals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRelayArrivals(com.bms.processing.repository.IntakeRelayArrivalRepository relayArrivals) {
        this.relayArrivals = relayArrivals;
    }

    /**
     * A study the relay reported already has its own notice ("A new study was received"), so the generic "needs review", "no matching case"
     * and "awaiting verification" notices for it are not sent as well: one study, one announcement. A mismatch and an incomplete transfer are
     * different problems and are still announced.
     */
    private boolean announcedByRelay(IncomingStudyEvent event) {
        boolean overlapping = event.kind() == IncomingStudyEvent.Kind.NEEDS_REVIEW || event.kind() == IncomingStudyEvent.Kind.UNMATCHED
                || event.kind() == IncomingStudyEvent.Kind.READY_TO_CONFIRM;

        return overlapping && relayArrivals != null && relayArrivals.existsByDiscoveredStudyId(event.studyId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onIncomingStudy(IncomingStudyEvent event) {
        if (announcedByRelay(event)) {
            return;
        }

        safely("incoming study", () -> {
            NotificationCategory category;
            String title;
            String body = "Open Upcoming to review it.";

            switch (event.kind()) {
                case NEEDS_REVIEW -> {
                    category = NotificationCategory.INCOMING_STUDY_REVIEW;
                    title = "An incoming study needs review";
                }
                case UNMATCHED -> {
                    category = NotificationCategory.INCOMING_STUDY_REVIEW;
                    title = "An incoming study has no matching case";
                }
                case DEMOGRAPHIC_MISMATCH -> {
                    category = NotificationCategory.DEMOGRAPHIC_MISMATCH;
                    title = "An incoming study does not match its case";
                }
                case INCOMPLETE_TRANSFER -> {
                    category = NotificationCategory.INCOMPLETE_TRANSFER;
                    title = "An image transfer looks incomplete";
                }
                case READY_TO_CONFIRM -> {
                    category = NotificationCategory.INCOMING_STUDY_REVIEW;
                    title = "An incoming study is awaiting verification";
                    body = "Open Upcoming to verify its identity, its case and that it is complete.";
                }
                default -> {
                    return;
                }
            }

            String site = endpoints.findById(event.endpointId()).map(e -> e.getSiteName()).orElse(null);
            Optional<DiscoveredStudyEntity> study = studies.findById(event.studyId());
            Long caseId = study.map(DiscoveredStudyEntity::getMatchCaseId).orElse(null);

            publisher.publish(NotificationRequest.of(category, "INCSTUDY:" + event.studyId() + ":" + event.kind())
                    .withText(title, body)
                    .withStudy(event.studyId())
                    .withCase(caseId, site, ownerOf(caseId)));
        });
    }

    // ------------------------------------------------------------------ tasks and ownership

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onTaskAssigned(TaskAssigned event) {
        safely("task assigned", () -> tasks.findById(event.taskId()).ifPresent(task -> {
                        publisher.publish(NotificationRequest.of(NotificationCategory.TASK_ASSIGNED,
                            "TASKASSIGN:" + task.getId() + ":" + event.assigneeUserId() + ":" + task.getUpdatedAt().toEpochMilli())
                    .withText("A task was assigned to you", "Open Tasks to see it.")
                    .withTask(task.getId(), event.assigneeUserId())
                    .withCase(task.getCaseRecordId(), task.getSiteName(), null)
                    .withRecipients(Set.of(event.assigneeUserId()))
                    .withActor(event.actorUserId()));
        }));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onCaseAssigned(CaseAssigned event) {
        safely("case assigned", () -> {
            Optional<CaseAssignmentEntity> assignment = assignments.findByCaseRecordId(event.caseId());
            long stamp = assignment.map(a -> a.getAssignedAt().toEpochMilli()).orElse(0L);
            String site = cases.findById(event.caseId()).map(CaseRecordEntity::getSiteName).orElse(null);

            publisher.publish(NotificationRequest.of(NotificationCategory.CASE_ASSIGNED,
                            "CASEASSIGN:" + event.caseId() + ":" + event.ownerUserId() + ":" + stamp)
                    .withText("A case was assigned to you", "Open the case from Overview to see it.")
                    .withCase(event.caseId(), site, event.ownerUserId())
                    .withRecipients(Set.of(event.ownerUserId()))
                    .withActor(event.actorUserId()));
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTaskDeadline(TaskDeadline event) {
        safely("task deadline", () -> tasks.findById(event.taskId()).ifPresent(task -> {
            // a task closed since the job looked is not late any more: never raise an alert for work that is done
            if (task.getStatus() != null && task.getStatus().isClosed()) {
                return;
            }

            boolean overdue = event.kind() == DeadlineKind.OVERDUE;
            NotificationCategory category = overdue ? NotificationCategory.TASK_OVERDUE : NotificationCategory.TASK_DUE_SOON;
                        // an unassigned task cannot tell anyone; fall back to the person who created it
            String recipient = task.getAssigneeUserId() != null ? task.getAssigneeUserId() : task.getCreatedByUserId();

            if (recipient == null) {
                return;
            }

            // 10192026 publishCycle: once a completed task's alert has been resolved, reopening it while it is still overdue raises a new one
            publisher.publishCycle(NotificationRequest.of(category,
                            "TASKDL:" + event.kind() + ":" + task.getId() + ":" + (task.getDueAt() == null ? 0 : task.getDueAt().getEpochSecond()))
                    .withText(overdue ? "A task is overdue" : "A task is approaching its deadline", "Open Tasks to see it.")
                    .withTask(task.getId(), task.getAssigneeUserId())
                    .withCase(task.getCaseRecordId(), task.getSiteName(), null)
                    .withRecipients(Set.of(recipient)));
        }));
    }

    // ------------------------------------------------------------------ cases, vendors, issues, shares

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onVendorStatus(VendorStatusChangedEvent event) {
        if (!"ERROR".equals(event.toStatus())) {
            return;
        }

        safely("vendor failure", () -> {
            String site = cases.findById(event.caseId()).map(CaseRecordEntity::getSiteName).orElse(null);

            publisher.publish(NotificationRequest.of(NotificationCategory.THIRD_PARTY_FAILURE,
                            "VENDOR:" + event.caseId() + ":" + event.vendor() + ":" + event.at().toEpochMilli())
                    .withText("A third-party processing step failed", "A vendor reported an error. Open Errors to see it.")
                    .withCase(event.caseId(), site, ownerOf(event.caseId()))
                    .withAttribute(NotificationRequest.VENDOR, event.vendor()));
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onIssueCreated(CaseIssueCreated event) {
        // an issue raised by protocol validation already has its own, more specific notification
        if (!event.blocking() || com.bms.processing.service.protocol.ProtocolValidationService.ACTOR.equals(event.createdBy())) {
            return;
        }

        safely("case issue", () -> {
            String site = cases.findById(event.caseId()).map(CaseRecordEntity::getSiteName).orElse(null);

            publisher.publish(NotificationRequest.of(NotificationCategory.WORKFLOW_BLOCKER, "ISSUE:" + event.issueId())
                    .withText("A case is blocked by an issue", "A blocking issue was raised. Open Errors to see it.")
                    .withIssue(event.issueId())
                    .withCase(event.caseId(), site, ownerOf(event.caseId()))
                    .withAttribute(NotificationRequest.ISSUE_TYPE, issueType(event.issueId())));
        });
    }

    /** A blocking issue was resolved: whoever was waiting on the case hears that it is moving again. Other issues say nothing. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onIssueResolved(CaseIssueResolved event) {
        if (!event.blocking()) {
            return;
        }

        safely("issue resolved", () -> {
            String site = cases.findById(event.caseId()).map(CaseRecordEntity::getSiteName).orElse(null);
            Set<String> resolver = userIdByUsername(event.resolvedBy());

            NotificationRequest request = NotificationRequest.of(NotificationCategory.WORKFLOW_UNBLOCKED,
                            "ISSUERESOLVED:" + event.issueId())
                    .withText("A blocking issue was resolved", "A case is no longer held up by this issue. Open Errors or Processing to see it.")
                    .withIssue(event.issueId())
                    .withCase(event.caseId(), site, ownerOf(event.caseId()))
                    .withAttribute(NotificationRequest.ISSUE_TYPE, issueType(event.issueId()));

            // the person who resolved it knows; the login name maps to one subject only when it is unambiguous
            publisher.publish(resolver.size() == 1 ? request.withActor(resolver.iterator().next()) : request);
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onHealthChanged(com.bms.processing.service.health.HealthStatusChanged event) {
        safely("system health", () -> {
            boolean down = event.status() == com.bms.processing.model.HealthStatus.DOWN;
            NotificationSeverity severity = DefaultSeverities.forHealth(event.recovered(), down,
                    event.criticality() == com.bms.processing.model.HealthCriticality.CRITICAL);
            String title = event.recovered() ? "A system component recovered" : down ? "A system component is down" : "A system component is degraded";

            // one key per incident state: repeats of the same state are not announced again, a new incident is
            publisher.publish(NotificationRequest.of(NotificationCategory.SYSTEM_HEALTH, severity,
                            "HEALTH:" + event.componentId() + ":" + (event.recovered() ? "OK" : event.status()) + ":" + event.at().getEpochSecond())
                    .withText(title, event.componentName() + ": " + event.message() + " Open System Health to see more."));
        });
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onProtocolValidationFailed(com.bms.processing.service.protocol.ProtocolValidationFailed event) {
        safely("protocol validation", () -> {
            String fingerprint = event.fingerprint() == null ? "-" : event.fingerprint().substring(0, Math.min(16, event.fingerprint().length()));

            // the key holds the series set that failed: the same failure is announced once, a different one again
            publisher.publish(NotificationRequest.of(NotificationCategory.PROTOCOL_VALIDATION_FAILED,
                            "PROTO:" + event.validationId() + ":" + fingerprint)
                    .withText("A study did not meet its protocol", "Required series were not found. Open Upcoming, then the study, to see which.")
                    .withStudy(event.studyId())
                    .withCase(event.caseId(), event.siteName(), ownerOf(event.caseId())));
        });
    }

    /** Plain listener on purpose: the failure is raised inside a transaction that then rolls back. */
    @EventListener
    public void onShareDeliveryFailed(SecureShareDeliveryFailed event) {
        safely("share delivery", () -> {
            Set<String> creator = userIdByUsername(event.createdBy());

            publisher.publish(NotificationRequest.of(NotificationCategory.SECURE_SHARE_DELIVERY_FAILED,
                            "SHAREFAIL:" + event.shareId() + ":" + System.currentTimeMillis() / 60_000)
                    .withText("A secure share email was not delivered", "Check the share in the patient file section and try again.")
                    .withCase(event.caseId(), null, null)
                    .withRecipients(creator));
        });
    }

    // ------------------------------------------------------------------ helpers

    /** The kind of an issue as plain words (never its description), or null when it cannot be read. */
    private String issueType(Long issueId) {
        return issueId == null ? null : issues.findById(issueId).map(i -> i.getIssueType() == null ? null : com.bms.processing.service.notification.automation.AutomationRuleEngine.words(i.getIssueType().name())).orElse(null);
    }

    private String ownerOf(Long caseId) {
        return caseId == null ? null : assignments.findByCaseRecordId(caseId).map(CaseAssignmentEntity::getOwnerUserId).orElse(null);
    }

    Set<String> userIdByUsername(String username) {
        if (username == null) {
            return Set.of();
        }

        return users.findAll().stream()
                .filter(u -> username.equalsIgnoreCase(u.getUsername()))
                .map(AppUserEntity::getSubject)
                .collect(java.util.stream.Collectors.toSet());
    }

    private static void safely(String what, Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ex) {
            log.warn("Notification for {} failed: {}", what, ex.getClass().getSimpleName());
        }
    }
}
