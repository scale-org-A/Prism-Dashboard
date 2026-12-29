package com.bms.processing.navigation;

import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.TaskSource;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 10202026 Where a task or a notification leads. Pure rules: ids in, destination out; nothing is opened, changed or looked up here. */
class DeepLinksTest {

    private static NotificationEntity notification(NotificationCategory category) {
        NotificationEntity n = new NotificationEntity();
        n.setCategory(category);
        n.setTitle("Synthetic");

        return n;
    }

    private static CaseTaskEntity task(TaskSource source, String ref, Long caseId, Long issueId) {
        CaseTaskEntity t = new CaseTaskEntity();
        t.setTitle("Synthetic task");
        t.setSourceType(source);
        t.setSourceRef(ref);
        t.setCaseRecordId(caseId);
        t.setRelatedIssueId(issueId);

        return t;
    }

    // ------------------------------------------------------------ notifications

    @Test
    void aNewOrderOpensThePatientsOrdersWithThatOrderSelected() {
        for (NotificationCategory category : new NotificationCategory[] {NotificationCategory.ORDER_CREATED, NotificationCategory.ORDER_OVERDUE,
                NotificationCategory.ORDER_BLOCKED, NotificationCategory.ORDER_READY_FOR_BMS, NotificationCategory.ORDER_ESCALATED}) {
            NotificationEntity n = notification(category);
            n.setCaseRecordId(7L);
            n.setOrderId(31L);

            DeepLink link = DeepLinks.forNotification(n);

            assertEquals(DeepLink.Kind.PATIENT, link.kind(), category.name());
            assertEquals(7L, link.caseId());
            assertEquals(PatientTab.ORDERS, link.tab());
            assertEquals(31L, link.orderId());
        }
    }

    @Test
    void anOrderNotificationFromBeforeTheIdWasStoredIsFoundInItsKey() {
        NotificationEntity created = notification(NotificationCategory.ORDER_CREATED);
        created.setCaseRecordId(7L);
        created.setDedupeKey("ORDER:44:CREATED");

        NotificationEntity overdue = notification(NotificationCategory.ORDER_OVERDUE);
        overdue.setCaseRecordId(7L);
        overdue.setDedupeKey("ORDERDL:45:OVERDUE");

        assertEquals(44L, DeepLinks.forNotification(created).orderId());
        assertEquals(45L, DeepLinks.forNotification(overdue).orderId());
    }

    @Test
    void aBlockingIssueOpensThePatientsIssuesWithThatIssueFocused() {
        NotificationEntity n = notification(NotificationCategory.WORKFLOW_BLOCKER);
        n.setCaseRecordId(9L);
        n.setIssueId(12L);

        DeepLink link = DeepLinks.forNotification(n);

        assertEquals(PatientTab.ISSUES, link.tab());
        assertEquals(12L, link.issueId());

        NotificationEntity old = notification(NotificationCategory.WORKFLOW_UNBLOCKED);
        old.setCaseRecordId(9L);
        old.setDedupeKey("ISSUERESOLVED:13");

        assertEquals(13L, DeepLinks.forNotification(old).issueId(), "found in the key when no id was stored");
    }

    @Test
    void anIncomingStudyOpensItsIntakeCandidateNotACase() {
        NotificationEntity n = notification(NotificationCategory.INCOMING_STUDY_REVIEW);
        n.setStudyId(88L);
        n.setCaseRecordId(3L);

        DeepLink link = DeepLinks.forNotification(n);

        assertEquals(DeepLink.Kind.STUDY, link.kind());
        assertEquals(88L, link.studyId());
        assertNull(link.caseId(), "the candidate is what was announced, even when it already matches a case");
    }

    @Test
    void overdueProcessingOpensThePatientOverview() {
        NotificationEntity n = notification(NotificationCategory.TURNAROUND_EXCEEDED);
        n.setCaseRecordId(5L);

        assertEquals(DeepLink.patient(5L, PatientTab.OVERVIEW), DeepLinks.forNotification(n));
    }

    @Test
    void aCaseReadyForReviewOpensItsPatientRecord() {
        NotificationEntity n = notification(NotificationCategory.CASE_PROCESSED);
        n.setCaseRecordId(5L);

        assertEquals(DeepLink.patient(5L, PatientTab.OVERVIEW), DeepLinks.forNotification(n));
    }

    @Test
    void systemEventsOpenTheirExistingAdministrationPage() {
        assertEquals("manage/health", DeepLinks.forNotification(notification(NotificationCategory.SYSTEM_HEALTH)).route());
        assertEquals("manage/alerts", DeepLinks.forNotification(notification(NotificationCategory.EMAIL_DELIVERY_FAILED)).route());
    }

    @Test
    void aTaskNotificationOpensTheTaskAndAThirdPartyFailureTheProcessingTab() {
        NotificationEntity assigned = notification(NotificationCategory.TASK_ASSIGNED);
        assigned.setTaskId(4L);

        assertEquals(DeepLink.task(4L), DeepLinks.forNotification(assigned));

        NotificationEntity vendor = notification(NotificationCategory.THIRD_PARTY_FAILURE);
        vendor.setCaseRecordId(8L);

        assertEquals(PatientTab.THIRD_PARTY, DeepLinks.forNotification(vendor).tab());
    }

    @Test
    void aNotificationWithNothingToPointAtHasNoLink() {
        assertFalse(DeepLinks.forNotification(notification(NotificationCategory.ORDER_CREATED)).isNavigable(), "no patient, nowhere to go");
        assertFalse(DeepLinks.forNotification(null).isNavigable());
    }

    @Test
    void everyCategoryHasARule() {
        for (NotificationCategory category : NotificationCategory.values()) {
            NotificationEntity n = notification(category);
            n.setCaseRecordId(1L);
            n.setStudyId(2L);
            n.setTaskId(3L);

            assertTrue(DeepLinks.forNotification(n).isNavigable(), category + " leads somewhere when the ids are there");
        }
    }

    // ------------------------------------------------------------ tasks

    @Test
    void aCdOrLinksPreparationTaskOpensThePatientOrdersWithItsOrder() {
        DeepLink fulfil = DeepLinks.forTask(task(TaskSource.ORDER, "order:31:fulfil", 7L, null));
        DeepLink review = DeepLinks.forTask(task(TaskSource.ORDER, "order:32:review", 7L, null));

        assertEquals(DeepLink.patient(7L, PatientTab.ORDERS, 31L, null), fulfil);
        assertEquals(32L, review.orderId());
    }

    @Test
    void aPatientIssueTaskOpensThePatientIssuesAtThatIssue() {
        DeepLink link = DeepLinks.forTask(task(TaskSource.MANUAL, null, 7L, 55L));

        assertEquals(DeepLink.patient(7L, PatientTab.ISSUES, null, 55L), link);
    }

    @Test
    void anIntakeTaskOpensItsStudyAndAWorkflowTaskTheCaseWhereItIs() {
        assertEquals(DeepLink.study(66L), DeepLinks.forTask(task(TaskSource.INCOMING_STUDY, "66", null, null)));
        assertEquals(DeepLink.patient(7L, PatientTab.DEFAULT), DeepLinks.forTask(task(TaskSource.MANUAL, null, 7L, null)),
                "the dialog picks the section for the stage the case is in");
    }

    @Test
    void aTaskAboutNoPatientHasNoTargetSoThePageOpensTheTaskItself() {
        assertFalse(DeepLinks.forTask(task(TaskSource.MANUAL, null, null, null)).isNavigable());
    }

    @Test
    void aMalformedReferenceNeverBecomesAWrongTarget() {
        DeepLink link = DeepLinks.forTask(task(TaskSource.ORDER, "order:abc:fulfil", 7L, null));

        assertEquals(DeepLink.patient(7L, PatientTab.DEFAULT), link, "no order id was read, so no order is selected");
        assertNull(link.orderId());
    }
}
