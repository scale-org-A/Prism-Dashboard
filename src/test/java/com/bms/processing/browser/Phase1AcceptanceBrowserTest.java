package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.service.SecureShareService;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

/**
 * Phase 1 claims that had never been seen in a real browser, now checked end to end against the real application:
 * role enforcement, soft delete and restore, completed-case corrections, persisted dashboard preferences,
 * secure-share code retry limits and the Invoice Sent control. All data is synthetic.
 */
class Phase1AcceptanceBrowserTest extends AbstractBrowserTest {

    @Autowired SecureShareService shareService;
    @Autowired PatientFileRepository fileRepository;

    // ------------------------------------------------------------ helpers

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private static void waitForGrid(Page page, String text) {
        page.getByText(text).first().waitFor();
    }

    private String deletionStatus(Long id) {
        return jdbc.queryForObject("select deletion_status from case_record where id = ?", String.class, id);
    }

    // ------------------------------------------------------------ 1. roles in a real session

    @Test
    void navigationAndRoutesFollowTheSignedInRole() {
        Page admin = loginAs("e2e-admin");
        admin.getByText("Manage").first().waitFor();
        String adminNav = String.join(",", admin.locator("vaadin-side-nav-item").allInnerTexts());
        assertTrue(adminNav.contains("Users") && adminNav.contains("Audit Log") && adminNav.contains("DICOM Configuration"),
                "an administrator in the PRISM group sees the administration pages: " + adminNav);

        Page user = loginAs("e2e-user");
        user.getByText("Manage").first().waitFor();
        String userNav = String.join(",", user.locator("vaadin-side-nav-item").allInnerTexts());
        assertFalse(userNav.contains("Users") || userNav.contains("Audit Log") || userNav.contains("DICOM Configuration"),
                "an ordinary user is not offered administrator pages: " + userNav);

        user.navigate(url("/manage/users"));
        user.locator("#page-not-found").waitFor(); // a page this account may not open looks like one that does not exist

        admin.navigate(url("/manage/users"));
        admin.getByText("User management is not configured").first().waitFor();
    }

    @Test
    void aViewerIsNotOfferedAnEditAndNothingIsStoredEvenIfTheBrowserIsTamperedWith() {
        CaseRecordEntity record = seedCase("VIEW1", PatientStatus.UPCOMING);

        Page viewer = loginAs("e2e-viewer");
        viewer.navigate(url("/upcoming"));
        viewer.getByText("TestpatientVIEW1").first().click();

        Locator dialog = overlay(viewer);
        dialog.getByLabel("First Name").waitFor();

        // the screen no longer offers what would be refused (changed in stage G; it used to offer Save and rely on the service)
        assertTrue(dialog.locator("vaadin-text-field[readonly]").count() > 0, "fields are read-only for a viewer");
        assertFalse(button(dialog, "Save").isEnabled(), "Save is disabled for a viewer");

        // defence in depth: unlock the controls in the browser and try anyway; the server must not store a change
        viewer.evaluate("() => {"
                + "const o = document.querySelector('vaadin-dialog-overlay[opened]');"
                + "const f = [...o.querySelectorAll('vaadin-text-field')].find(x => x.label === 'First Name');"
                + "f.readonly = false; f.value = 'Changed';"
                + "const s = [...o.querySelectorAll('vaadin-button')].find(b => b.textContent.trim() === 'Save');"
                + "s.disabled = false; s.removeAttribute('disabled'); s.click();"
                + "}");
        viewer.waitForTimeout(1500);

        assertEquals("Synthetic",
                jdbc.queryForObject("select patient_first_name from case_record where id = ?", String.class, record.getId()),
                "nothing is stored for a viewer, whatever the browser sends");
    }

    // ------------------------------------------------------------ 2. soft delete and restore

    @Test
    void anAdministratorCanMarkAPatientForDeletionAndRestoreIt() {
        CaseRecordEntity record = seedCase("DEL1", PatientStatus.UPCOMING);

        Page page = loginAs("e2e-admin");
        page.navigate(url("/upcoming"));
        page.getByText("TestpatientDEL1").first().click();

        button(overlay(page), "Delete Patient").click();
        overlay(page).getByLabel("Reason for deletion").fill("Synthetic test: remove");
        button(overlay(page), "Delete Patient").click();

        page.getByText("Patient marked for deletion.").first().waitFor();
        assertEquals("PENDING_DELETION", deletionStatus(record.getId()));

        page.navigate(url("/upcoming"));
        page.waitForTimeout(1500);
        assertEquals(0, page.getByText("TestpatientDEL1").count(), "a pending patient disappears from the normal list");

        page.navigate(url("/manage/patients"));
        page.getByText(Pattern.compile("Pending Deletion.*")).first().click();
        page.getByText("TestpatientDEL1").first().waitFor();
        page.waitForTimeout(1000); // 10202026: let the pending list finish rendering; a click during the re-render is lost (fails only late in a long suite)
        button(page.locator("body"), "Restore").first().click();
        page.getByText("Patient restored.").first().waitFor();

        assertEquals("ACTIVE", deletionStatus(record.getId()));

        page.navigate(url("/upcoming"));
        page.getByText("TestpatientDEL1").first().waitFor();
    }

    // ------------------------------------------------------------ 3. corrections of completed cases

    @Test
    void aCompletedCaseCanBeReopenedForCorrectionWithoutChangingItsCompletionDate() {
        CaseRecordEntity record = seedCase("COR1", PatientStatus.COMPLETED);
        LocalDateTime completed = LocalDateTime.of(2026, 3, 2, 9, 30);
        jdbc.update("update case_record set completed_date = ?, processed_date = ? where id = ?",
                completed, completed.minusDays(1), record.getId());

        Page page = loginAs("e2e-admin");
        page.navigate(url("/completed"));
        page.getByText("TestpatientCOR1").first().click();

        button(overlay(page), "Request Correction").click();
        overlay(page).getByLabel("Reason for correction").fill("Synthetic test: wrong report attached");
        button(overlay(page), "Request Correction").click();

        page.getByText("Correction requested.").first().waitFor();

        assertEquals("REPORT_CORRECTION_REQUIRED",
                jdbc.queryForObject("select patient_status from case_record where id = ?", String.class, record.getId()));
        assertEquals(completed.toString().replace('T', ' ') + ":00",
                jdbc.queryForObject("select to_char(completed_date, 'YYYY-MM-DD HH24:MI:SS') from case_record where id = ?",
                        String.class, record.getId()).replace(".0", ""),
                "the original completion time is untouched");
        assertEquals(1, jdbc.queryForObject(
                "select count(*) from case_correction where case_record_id = ? and status = 'OPEN'", Integer.class, record.getId()));
    }

    // ------------------------------------------------------------ 4. persisted dashboard preferences

    @Test
    void dashboardPreferencesSurviveAReloadAndFollowTheUserToAnotherBrowser() {
        Page first = loginAs("e2e-admin");
        first.getByText("Recent Activity").first().waitFor();

        first.getByText("Customize").first().click();
        overlay(first).getByLabel("Recent Activity").uncheck();
        button(overlay(first), "Save").click();
        first.waitForTimeout(1000);

        first.reload();
        first.getByText("Needs Attention").first().waitFor();
        assertEquals(0, first.getByText("Recent Activity").count(), "hidden after a reload");

        Page second = loginAs("e2e-admin");
        second.getByText("Needs Attention").first().waitFor();
        assertEquals(0, second.getByText("Recent Activity").count(), "a second browser of the same user sees the same layout");

        second.getByText("Customize").first().click();
        button(overlay(second), "Reset to defaults").click();
        second.reload();
        second.getByText("Recent Activity").first().waitFor();

        assertEquals(0, jdbc.queryForObject(
                "select count(*) from user_dashboard_preference where keycloak_user_id = ?", Integer.class,
                E2eSecurityConfiguration.subjectOf("e2e-admin")), "reset removes the stored row");
    }

    // ------------------------------------------------------------ 5. secure share code limits

    @Test
    void aShareLocksOutGuessingEvenWhenTheCorrectCodeIsThenEntered() {
        CaseRecordEntity record = seedCase("SHR1", PatientStatus.COMPLETED);

        PatientFileEntity file = new PatientFileEntity();
        file.setCaseRecordId(record.getId());
        file.setFileName("stored-synthetic.pdf");
        file.setOriginalFileName("synthetic.pdf");
        file.setFileType("pdf");
        file.setSource("MANUAL");
        file.setUploadedBy("e2e");
        file.setFileDate(LocalDate.now());
        file.setContentType("application/pdf");
        file.setFileSize(10L);
        file.setStoragePath("not-on-disk");
        file = fileRepository.save(file);

        SecurityContextHolder.getContext().setAuthentication(new TestingAuthenticationToken("e2e-admin", "n/a", "ROLE_ADMIN"));
        SecureShareService.CreatedSecureShare created;

        try {
            created = shareService.createShare(record, "Synthetic Recipient", "recipient@example.test",
                    Set.of(file), LocalDateTime.now().plusDays(2), true, true, 5, "e2e-admin");
        } finally {
            SecurityContextHolder.clearContext();
        }

        Page visitor = anonymousPage();
        visitor.navigate(url("/share/" + created.rawToken()));
        visitor.getByText("Verification Required").first().waitFor();

        button(visitor.locator("body"), "Send Verification Code").click();
        visitor.getByPlaceholder("Enter 6-digit verification code").waitFor();

        ArgumentCaptor<String> code = ArgumentCaptor.forClass(String.class);
        verify(emailService, atLeastOnce()).sendSecureShareAccessCode(anyString(), anyString(), code.capture());
        String correct = code.getValue();
        String wrong = correct.equals("000000") ? "111111" : "000000";

        for (int attempt = 0; attempt < 5; attempt++) {
            visitor.getByPlaceholder("Enter 6-digit verification code").fill(wrong);
            button(visitor.locator("body"), "Verify").click();
            visitor.waitForLoadState();
        }

        visitor.getByPlaceholder("Enter 6-digit verification code").fill(correct);
        button(visitor.locator("body"), "Verify").click();
        visitor.waitForLoadState();

        assertEquals(0, visitor.getByText("synthetic.pdf").count(), "the files are not shown after five wrong attempts");
        assertTrue(jdbc.queryForObject("select total_failed_attempts from case_secure_share where case_record_id = ?",
                Integer.class, record.getId()) >= 5, "failed attempts were counted and kept (they are not rolled back)");
        assertEquals(0, jdbc.queryForObject("select count(*) from case_secure_share where case_record_id = ? and verified_at is not null",
                Integer.class, record.getId()), "the share was never verified");
    }

    // ------------------------------------------------------------ 6. invoice sent control

    @Test
    void invoiceSentIsEditableByAdministratorsAndBmsButReadOnlyForOthers() {
        CaseRecordEntity record = seedCase("INV1", PatientStatus.COMPLETED);
        jdbc.update("update case_record set completed_date = now(), processed_date = now() where id = ?", record.getId());

        Page viewer = loginAs("e2e-viewer");
        viewer.navigate(url("/completed"));
        viewer.getByText("TestpatientINV1").first().waitFor();
        Locator viewerPicker = viewer.locator("vaadin-grid vaadin-date-picker").first();
        assertTrue(viewerPicker.getAttribute("readonly") != null, "the viewer's Invoice Sent field is read-only");

        Page admin = loginAs("e2e-admin");
        admin.navigate(url("/completed"));
        admin.getByText("TestpatientINV1").first().waitFor();
        Locator picker = admin.locator("vaadin-grid vaadin-date-picker").first();
        assertTrue(picker.getAttribute("readonly") == null, "an administrator can edit it");

        picker.locator("input").fill("1/20/2026");
        picker.locator("input").press("Enter");
        admin.waitForTimeout(1500);

        assertEquals(java.sql.Date.valueOf("2026-01-20"),
                jdbc.queryForObject("select invoice_sent_date from case_record where id = ?", java.sql.Date.class, record.getId()));
    }
}
