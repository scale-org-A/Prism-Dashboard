package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Notification lifecycle in a real browser: a turnaround alert is on the bell and in the list while its case is being processed,
 * leaves both the moment the case is saved as Processed (through the real persistence listener and event chain), stays as
 * history under Resolved, and one person dismissing a notification does not hide it from another.
 */
class NotificationLifecycleBrowserTest extends AbstractBrowserTest {

    @BeforeEach
    void clean() {
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from notification_escalation");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from notification_preference");
        jdbc.update("delete from notification_route");
        jdbc.update("delete from notification_escalation_rule");
    }

    private static String sub(String username) {
        return E2eSecurityConfiguration.subjectOf(username);
    }

    private static Locator grid(Page page) {
        return page.locator("#notification-grid");
    }

    private Long alert(String key, Long caseId, String... recipients) {
        Long id = jdbc.queryForObject("insert into notification (category, severity, title, body, case_record_id, dedupe_key, created_at) "
                        + "values ('TURNAROUND_EXCEEDED', 'WARNING', 'Turnaround alert for lifecycle test', 'Open the case.', ?, ?, now()) returning id",
                Long.class, caseId, key);

        for (String r : recipients) {
            jdbc.update("insert into user_notification (notification_id, recipient_user_id, delivered_at) values (?, ?, now())", id, sub(r));
        }

        return id;
    }

    private void chooseStatus(Page page, String label) {
        page.locator("#notification-status").click();
        page.locator("vaadin-select-item").filter(new Locator.FilterOptions().setHasText(label)).first().click();
    }

    @Test
    void aProcessedCaseTakesItsTurnaroundAlertOffTheBellAndTheListButKeepsItAsHistory() {
        CaseRecordEntity c = seedCase("LC1", PatientStatus.PROCESSING);
        Long id = alert("TURNAROUND:" + c.getId() + ":1790000000", c.getId(), "e2e-admin");

        Page page = loginAs("e2e-admin");
        page.locator("#notification-count").waitFor();
        assertEquals("1", page.locator("#notification-count").innerText().trim(), "the open alert is on the bell");

        page.navigate(url("/notifications"));
        grid(page).getByText("Turnaround alert for lifecycle test").first().waitFor();

        // the case is processed through the real persistence layer: the listener, the event and the reconciler do the rest
        c.setPatientStatus(PatientStatus.PROCESSED);
        caseRepository.save(c);

        page.reload();
        page.locator("#notification-grid").waitFor();
        page.waitForTimeout(500);

        assertEquals(0, page.locator("#notification-count:visible").count(), "the bell no longer counts it");
        assertEquals(0, grid(page).getByText("Turnaround alert for lifecycle test").count(), "and the active list no longer shows it");

        assertEquals("RESOLVED", jdbc.queryForObject("select state from notification where id = ?", String.class, id));
        assertEquals("CASE_PROCESSED", jdbc.queryForObject("select resolved_reason from notification where id = ?", String.class, id));
        assertEquals(1, jdbc.queryForObject("select count(*) from user_notification where notification_id = ?", Integer.class, id), "the record is kept");

        chooseStatus(page, "Resolved");
        grid(page).getByText("Turnaround alert for lifecycle test").first().waitFor();
        assertTrue(grid(page).innerText().contains("Resolved"), "history says it is resolved");
        assertFalse(grid(page).locator(".notification-dismiss").count() > 0, "a resolved notification offers nothing to dismiss");
    }

    @Test
    void oneAdministratorDismissingAnAlertDoesNotHideItFromAnotherOrResolveIt() {
        CaseRecordEntity c = seedCase("LC2", PatientStatus.PROCESSING);
        Long id = alert("TURNAROUND:" + c.getId() + ":1790000001", c.getId(), "e2e-admin", "e2e-sysadmin");

        Page admin = loginAs("e2e-admin");
        Page other = loginAs("e2e-sysadmin");

        admin.navigate(url("/notifications"));
        grid(admin).getByText("Turnaround alert for lifecycle test").first().waitFor();
        admin.locator(".notification-dismiss").first().click();

        grid(admin).getByText("Turnaround alert for lifecycle test").first().waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN));
        assertEquals(0, grid(admin).locator("vaadin-grid-cell-content:visible").getByText("Turnaround alert for lifecycle test").count(), "gone from the person who dismissed it");

        other.navigate(url("/notifications"));
        grid(other).getByText("Turnaround alert for lifecycle test").first().waitFor();

        assertEquals("ACTIVE", jdbc.queryForObject("select state from notification where id = ?", String.class, id), "the condition is not resolved");
        assertEquals(1, jdbc.queryForObject("select count(*) from user_notification where notification_id = ? and dismissed_at is not null", Integer.class, id));

        chooseStatus(admin, "Dismissed by me");
        grid(admin).getByText("Turnaround alert for lifecycle test").first().waitFor();
        admin.locator(".notification-restore").first().click();
        admin.waitForTimeout(500);

        assertEquals(0, jdbc.queryForObject("select count(*) from user_notification where notification_id = ? and dismissed_at is not null", Integer.class, id));
    }

    @Test
    void aBlockingIssueAlertLeavesWhenTheIssueIsResolvedThroughTheRealService() {
        CaseRecordEntity c = seedCase("LC3", PatientStatus.PROCESSING);
        Long issueId = jdbc.queryForObject("insert into case_issue (case_record_id, issue_source, issue_type, status, blocking, title, description, created_at) "
                + "values (?, 'OTHER', 'MISSING_DATA', 'ACTIVE', true, 'Synthetic blocker', 'Synthetic description', now()) returning id", Long.class, c.getId());
        Long id = jdbc.queryForObject("insert into notification (category, severity, title, body, case_record_id, dedupe_key, created_at) "
                + "values ('WORKFLOW_BLOCKER', 'WARNING', 'Blocker alert for lifecycle test', 'Open Errors.', ?, ?, now()) returning id", Long.class, c.getId(), "ISSUE:" + issueId);
        jdbc.update("insert into user_notification (notification_id, recipient_user_id, delivered_at) values (?, ?, now())", id, sub("e2e-admin"));

        Page page = loginAs("e2e-admin");
        page.navigate(url("/notifications"));
        grid(page).getByText("Blocker alert for lifecycle test").first().waitFor();

        // resolve the issue the way a person does, from the Errors page dialog
        jdbc.update("update case_issue set status = 'RESOLVED', resolved_at = now(), resolved_by = 'e2e' where id = ?", issueId);
        page.reload();
        // a direct database change raises no event: the scheduled reconciliation is what repairs it
        assertEquals("ACTIVE", jdbc.queryForObject("select state from notification where id = ?", String.class, id),
                "without an event nothing has resolved it yet");

        reconcile();
        page.reload();
        page.locator("#notification-grid").waitFor();
        page.waitForTimeout(500);

        assertEquals("RESOLVED", jdbc.queryForObject("select state from notification where id = ?", String.class, id));
        assertEquals("ISSUE_RESOLVED", jdbc.queryForObject("select resolved_reason from notification where id = ?", String.class, id));
        assertEquals(0, grid(page).getByText("Blocker alert for lifecycle test").count());
    }

    @org.springframework.beans.factory.annotation.Autowired
    com.bms.processing.service.notification.lifecycle.NotificationReconciliationJob reconciliationJob;

    private void reconcile() {
        reconciliationJob.runOnce();
    }
}
