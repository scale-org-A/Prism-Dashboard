package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.service.DomainEvents.CaseIssueResolved;
import com.bms.processing.service.DomainEvents.CaseStatusChanged;
import com.bms.processing.service.VendorStatusChangedEvent;
import com.bms.processing.service.discovery.IncomingStudyEvent;
import com.bms.processing.service.order.OrderEvents.OrderChanged;
import com.bms.processing.service.task.TaskEvents.TaskChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Ends notifications as soon as the thing they were about changes: a case moves to Processed or Completed, a blocking issue is
 * resolved, a vendor stops reporting an error, an order is prepared or cancelled, a study stops being incomplete. Each handler
 * runs after the change has committed, so a rolled-back change resolves nothing, and is isolated: a problem here is logged by
 * exception type and never affects the work that raised the event.
 *
 * The handlers only ask the {@link NotificationReconciler} to compare the real state with the active notifications of that
 * case, order or study; the decision is made in one place. If a handler is missed (a crash between commit and handler) the
 * scheduled {@link NotificationReconciliationJob} resolves the same notifications on its next run.
 */
@Component
public class NotificationResolutionTriggers {

    private static final Logger log = LoggerFactory.getLogger(NotificationResolutionTriggers.class);

    private final NotificationReconciler reconciler;
    private final TransactionTemplate separateTransaction;

    public NotificationResolutionTriggers(NotificationReconciler reconciler, PlatformTransactionManager transactionManager) {
        this.reconciler = reconciler;

        // AFTER_COMMIT runs while the committed transaction is still bound to the thread; writing there would join it and never be
        // committed, so the work gets a transaction of its own
        this.separateTransaction = new TransactionTemplate(transactionManager);
        this.separateTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onCaseStatusChanged(CaseStatusChanged event) {
        safely("case status", () -> reconciler.reconcileCase(event.caseId()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onIssueResolved(CaseIssueResolved event) {
        safely("issue resolved", () -> reconciler.reconcileCase(event.caseId()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onVendorStatus(VendorStatusChangedEvent event) {
        safely("vendor status", () -> reconciler.reconcileCase(event.caseId()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onOrderChanged(OrderChanged event) {
        safely("order", () -> reconciler.reconcileCase(event.caseId()));
    }

    /** A task was completed, cancelled, reopened or given a new due time: its deadline alerts are re-judged, nothing else is. */
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onTaskChanged(TaskChanged event) {
        safely("task", () -> reconciler.reconcileTask(event.taskId()));
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT, fallbackExecution = true)
    public void onIncomingStudy(IncomingStudyEvent event) {
        safely("incoming study", () -> reconciler.reconcileStudy(event.studyId()));
    }

    private void safely(String what, Runnable action) {
        try {
            separateTransaction.executeWithoutResult(status -> action.run());
        } catch (RuntimeException ex) {
            log.warn("Resolving notifications after {} failed: {}", what, ex.getClass().getSimpleName());
        }
    }
}
