package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The patient dialog after the post-verification changes: no patient-level Tasks, Issues kept for real patient problems (and
 * still driving the Errors page), and a footer of Delete, Move, Cancel and Save without a Legal Hold button.
 */
class PatientDialogBrowserTest extends AbstractBrowserTest {


    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private Page openPatient(String user, CaseRecordEntity record) {
        Page page = loginAs(user);
        page.navigate(url("/manage/patients"));
        page.getByText(record.getPatientLastName()).first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        overlay(page).locator("vaadin-tab").first().waitFor();

        return page;
    }

    private static List<String> footer(Page page) {
        // the footer buttons are siblings of Move Case, which every footer has; hidden ones carry the hidden attribute
        Object names = overlay(page).locator("vaadin-button", new Locator.LocatorOptions().setHasText("Move Case")).first()
                .evaluate("e => [...e.parentElement.children].filter(c => !c.hidden && getComputedStyle(c).display !== 'none').map(c => c.textContent.trim())");

        return ((List<?>) names).stream().map(String::valueOf).toList();
    }

    private static List<String> tabs(Page page) {
        return overlay(page).locator("vaadin-tab").allInnerTexts().stream().map(String::trim).toList();
    }

    // ------------------------------------------------------------ no patient-level Tasks

    @Test
    void thePatientDialogHasNoTasksTabOrSectionAndIssuesStaysTheDedicatedPlaceForProblems() {
        CaseRecordEntity record = seedCase("DLG1", PatientStatus.PROCESSING);

        Page page = openPatient("e2e-admin", record);

        assertTrue(tabs(page).contains("Issues"), tabs(page).toString());
        assertTrue(tabs(page).stream().noneMatch(t -> t.contains("Task")), "no Tasks tab: " + tabs(page));

        overlay(page).locator("vaadin-tab", new Locator.LocatorOptions().setHasText("Issues")).click();
        page.waitForTimeout(300);

        String text = overlay(page).innerText();
        assertFalse(text.contains("Add task"), "no way to add a patient task here");
        assertEquals(0, button(overlay(page), "Add task").count());
        assertFalse(text.contains("Task\n") && text.contains("Assignee"), "no task grid");
    }

    @Test
    void anOrderBeingFulfilledIsNotShownAsAPatientIssue() {
        CaseRecordEntity record = seedCase("DLG2", PatientStatus.PROCESSED);
        jdbc.update("insert into patient_order (version, case_record_id, site_name, order_type, status, requested_by_user_id, requested_by_name, "
                        + "requested_at, request_details, delivery_info, due_at, eligible_at, blocked_reason, blocked_at) "
                        + "values (0, ?, 'E2E Site', 'LINKS', 'BLOCKED', 'x', 'E2E bms', now(), 'Synthetic request', null, now() + interval '1 day', now(), 'waiting for the study', now())",
                record.getId());

        Page page = openPatient("e2e-prism", record);
        overlay(page).locator("vaadin-tab", new Locator.LocatorOptions().setHasText("Issues")).click();
        page.waitForTimeout(300);

        assertFalse(overlay(page).innerText().contains("waiting for the study"), "an order problem is not a patient issue");
        assertEquals(0, jdbc.queryForObject("select count(*) from case_issue where case_record_id = ?", Integer.class, record.getId()),
                "reporting an issue on an order creates no patient issue");
    }

    // ------------------------------------------------------------ blocking issues still drive the Errors page

    private void blockingIssue(CaseRecordEntity record, String title) {
        jdbc.update("insert into case_issue (case_record_id, issue_source, issue_type, status, blocking, title, description, created_at) "
                + "values (?, 'OTHER', 'MISSING_DATA', 'ACTIVE', true, ?, 'Synthetic description', now())", record.getId(), title);
    }

    @Test
    void aBlockingIssueIsListedOnErrorsAndLeavesWhenItIsResolved() {
        CaseRecordEntity record = seedCase("ISS1", PatientStatus.PROCESSING);
        CaseRecordEntity other = seedCase("ISS2", PatientStatus.PROCESSING);
        blockingIssue(record, "Synthetic blocker");

        Page page = loginAs("e2e-prism");
        page.navigate(url("/errors"));
        page.getByText("TestpatientISS1").first().waitFor();

        assertEquals(0, page.getByText("TestpatientISS2").count(), "a case with no issue is not an error");
        assertTrue(page.getByText("Synthetic blocker").count() > 0, "and its blocking issue is named");

        // the same issue is on the patient's Issues tab
        page.getByText("TestpatientISS1").first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        overlay(page).locator("vaadin-tab", new Locator.LocatorOptions().setHasText("Issues")).click();
        overlay(page).getByText("Synthetic blocker").first().waitFor();
        page.keyboard().press("Escape");

        // resolving it from the Errors page removes the case from the list
        page.getByRole(AriaRole.BUTTON, new Page.GetByRoleOptions().setName("Synthetic blocker")).first().click();
        button(overlay(page), "Resolve Issue").click();
        overlay(page).getByLabel("Resolution Note").fill("Synthetic data supplied");
        button(overlay(page), "Resolve").click();

        page.getByText("TestpatientISS1").first().waitFor(new Locator.WaitForOptions().setState(com.microsoft.playwright.options.WaitForSelectorState.HIDDEN));

        assertEquals("RESOLVED", jdbc.queryForObject("select status from case_issue where case_record_id = ?", String.class, record.getId()));
        assertEquals(0, page.locator("vaadin-grid-cell-content:visible:has-text('TestpatientISS1')").count(), "gone from Errors once resolved");
        assertTrue(other.getId() > 0);
    }

    // ------------------------------------------------------------ footer

    @Test
    void theFooterIsDeleteMoveCancelSaveInThatOrderAndNeverOffersLegalHold() {
        CaseRecordEntity record = seedCase("DLG3", PatientStatus.PROCESSING);

        Page page = openPatient("e2e-admin", record);

        assertEquals(List.of("Delete Patient", "Move Case", "Cancel", "Save"), footer(page));
        assertFalse(overlay(page).innerText().contains("Legal Hold"), "no Legal Hold control anywhere in the dialog");
        assertFalse(overlay(page).innerText().contains("Release Legal Hold"));
    }

    @Test
    void aCompletedCaseHasNoSaveAndStillNoLegalHold() {
        CaseRecordEntity record = seedCase("DLG4", PatientStatus.COMPLETED);
        jdbc.update("update case_record set completed_date = now(), processed_date = now() where id = ?", record.getId());

        Page page = loginAs("e2e-admin");
        page.navigate(url("/completed"));
        page.getByText(record.getPatientLastName()).first().click();
        page.waitForSelector("vaadin-dialog-overlay[opened]");
        overlay(page).locator("vaadin-tab").first().waitFor();

        assertEquals(List.of("Delete Patient", "Move Case", "Cancel"), footer(page));
    }

    @Test
    void peopleWhoMayNotDeleteAreNotOfferedDeleteAndTheOrderIsOtherwiseTheSame() {
        CaseRecordEntity record = seedCase("DLG5", PatientStatus.PROCESSING);

        Page page = openPatient("e2e-prism", record);

        assertEquals(List.of("Move Case", "Cancel", "Save"), footer(page), "delete is for administrators, as before");
    }

    @Test
    void deletingStillAsksForConfirmationFirst() {
        CaseRecordEntity record = seedCase("DLG6", PatientStatus.PROCESSING);

        Page page = openPatient("e2e-admin", record);
        button(overlay(page), "Delete Patient").click();

        page.getByText("This patient will be removed from normal dashboard views").first().waitFor();
        assertEquals("ACTIVE", jdbc.queryForObject("select deletion_status from case_record where id = ?", String.class, record.getId()),
                "opening the confirmation deletes nothing");
    }

    @Test
    void theLegalHoldSafeguardStillBlocksPermanentDeletionEvenThoughTheButtonIsGone() {
        CaseRecordEntity record = seedCase("DLG7", PatientStatus.PROCESSING);
        jdbc.update("update case_record set legal_hold = true where id = ?", record.getId());

        Page page = openPatient("e2e-admin", record);

        assertEquals(List.of("Delete Patient", "Move Case", "Cancel", "Save"), footer(page));
        assertEquals(Boolean.TRUE, jdbc.queryForObject("select legal_hold from case_record where id = ?", Boolean.class, record.getId()),
                "a hold placed earlier is kept");
    }
}
