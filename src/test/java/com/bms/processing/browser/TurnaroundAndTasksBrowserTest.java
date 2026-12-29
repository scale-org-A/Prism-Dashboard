package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.1 stage C in a real browser: the one Tasks page (scopes, claim and release, blocked tasks), and case turnaround on
 * Summary and Analytics (overdue only when actionable, paused while blocked).
 */
class TurnaroundAndTasksBrowserTest extends AbstractBrowserTest {

    @BeforeEach
    void clean() {
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private void task(String title, String status, String scope, String team, String assigneeId, String assigneeName, Instant due) {
        jdbc.update("insert into case_task (version, title, created_by_user_id, created_by_name, assignee_user_id, assignee_name, priority, status, due_at, "
                        + "created_at, updated_at, source_type, scope, assigned_team) values (0, ?, 'x', 'someone', ?, ?, 'NORMAL', ?, ?, now(), now(), 'MANUAL', ?, ?)",
                title, assigneeId, assigneeName, status, due == null ? null : Timestamp.from(due), scope, team);
    }

    private Page tasksPage(String user, String scope) {
        Page page = loginAs(user);
        page.navigate(url("/tasks?scope=" + scope));
        page.locator("#tasks-scope").waitFor();
        page.locator("vaadin-grid").first().waitFor();

        return page;
    }

    // ------------------------------------------------------------ the Tasks page

    @Test
    void aTeamMemberSeesTheTeamsUnclaimedTaskClaimsItAndCanReleaseIt() {
        task("Shared PRISM work", "OPEN", "TEAM", "PRISM", null, null, null);

        Page page = tasksPage("e2e-prism", "team");
        page.getByText("Shared PRISM work").first().waitFor();
        assertTrue(page.locator("vaadin-grid").first().innerText().contains("Team: PRISM"));

        page.locator("vaadin-button.task-claim").first().click();
        page.getByText("Task claimed.").first().waitFor();

        assertEquals(E2eSecurityConfiguration.subjectOf("e2e-prism"),
                jdbc.queryForObject("select assignee_user_id from case_task where title = 'Shared PRISM work'", String.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from case_task_event e join case_task t on t.id = e.task_id where t.title = 'Shared PRISM work' and e.event_type = 'CLAIMED'",
                Integer.class), "the claim is in the task's history");

        page.locator("vaadin-button.task-release").first().waitFor();
        page.locator("vaadin-button.task-release").first().click();
        page.getByText("Task released.").first().waitFor();

        assertEquals(null, jdbc.queryForObject("select assignee_user_id from case_task where title = 'Shared PRISM work'", String.class));
    }

    @Test
    void aPersonOutsideTheTeamDoesNotSeeItsTasksUnderTeam() {
        task("Shared PRISM work", "OPEN", "TEAM", "PRISM", null, null, null);

        Page page = tasksPage("e2e-user", "team");
        page.locator("vaadin-grid").first().waitFor();
        page.waitForTimeout(800);

        assertFalse(page.locator("vaadin-grid").first().innerText().contains("Shared PRISM work"), "e2e-user belongs to no team");
    }

    @Test
    void anotherMemberCannotReleaseATaskSomeoneElseHolds() {
        task("Held PRISM work", "OPEN", "TEAM", "PRISM", E2eSecurityConfiguration.subjectOf("e2e-prism"), "E2E prism", null);

        Page other = tasksPage("e2e-prism2", "team");
        other.getByText("Held PRISM work").first().waitFor();

        assertEquals(0, other.locator("vaadin-button.task-release").count(), "only the holder or an administrator is offered Release");
        assertEquals(0, other.locator("vaadin-button.task-claim").count(), "and a held task cannot be claimed");

        Page holder = tasksPage("e2e-prism", "team");
        holder.locator("vaadin-button.task-release").first().waitFor();
    }

    @Test
    void aBlockedTaskIsLabelledAndNeverCountedOverdue() {
        Instant late = Instant.now().minus(Duration.ofDays(3));
        task("Open and late", "OPEN", "INDIVIDUAL", null, null, null, late);
        task("Blocked and late", "BLOCKED", "INDIVIDUAL", null, null, null, late);

        Page overdue = tasksPage("e2e-user", "overdue");
        overdue.getByText("Open and late").first().waitFor();
        assertFalse(overdue.locator("vaadin-grid").first().innerText().contains("Blocked and late"), "not in the overdue list");

        Page all = tasksPage("e2e-user", "all");
        all.getByText("Blocked and late").first().waitFor();
        String grid = all.locator("vaadin-grid").first().innerText();
        assertTrue(grid.contains("Blocked"), "labelled, not just coloured");
        assertEquals(1, ((Number) all.evaluate("document.querySelector('vaadin-grid').shadowRoot.querySelectorAll('[part~=\"task-blocked\"]').length > 0 ? 1 : 0")).intValue(),
                "the blocked row carries its own style part");
        // the late-but-actionable task shows the Overdue badge, the blocked one does not
        assertEquals(1, all.locator("vaadin-grid").first().getByText("Overdue", new Locator.GetByTextOptions().setExact(true)).count());
    }

    @Test
    void aTeamTaskCanBeCreatedWithItsTeamFromTheDialog() {
        Page page = tasksPage("e2e-prism", "all");

        page.locator("#tasks-new").click();
        Locator dialog = overlay(page);
        dialog.getByLabel("Title").fill("Prepare the shipment");

        page.locator("#task-scope").click();
        page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("Team")).click();
        page.locator("#task-team").waitFor();
        page.locator("#task-team").click();
        page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("PRISM")).click();
        button(dialog, "Create task").click();
        page.getByText("Task created.").first().waitFor();

        assertEquals("TEAM", jdbc.queryForObject("select scope from case_task where title = 'Prepare the shipment'", String.class));
        assertEquals("PRISM", jdbc.queryForObject("select assigned_team from case_task where title = 'Prepare the shipment'", String.class));
    }

    @Test
    void aTeamTaskWithoutATeamIsRefusedWithAClearMessage() {
        Page page = tasksPage("e2e-prism", "all");

        page.locator("#tasks-new").click();
        Locator dialog = overlay(page);
        dialog.getByLabel("Title").fill("No team chosen");
        page.locator("#task-scope").click();
        page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("Team")).click();
        button(dialog, "Create task").click();

        page.getByText("Choose the team this task is for.").first().waitFor();
        assertEquals(0, jdbc.queryForObject("select count(*) from case_task where title = 'No team chosen'", Integer.class));
    }

    @Test
    void aViewerSeesTasksButNoClaimButtons() {
        task("Shared PRISM work", "OPEN", "TEAM", "PRISM", null, null, null);

        Page page = tasksPage("e2e-viewer", "all");
        page.getByText("Shared PRISM work").first().waitFor();

        assertEquals(0, page.locator("vaadin-button.task-claim").count());
    }

    // ------------------------------------------------------------ turnaround on Summary and Analytics

    private CaseRecordEntity acquiredDaysAgo(String suffix, int days) {
        CaseRecordEntity record = seedCase(suffix, PatientStatus.PROCESSING);
        jdbc.update("delete from case_status_event where case_record_id = ?", record.getId());
        jdbc.update("insert into case_status_event (case_record_id, from_status, to_status, occurred_at, actor) values (?, 'UPCOMING', 'ACQUIRED', ?, 'e2e')",
                record.getId(), Timestamp.from(Instant.now().minus(Duration.ofDays(days))));
        jdbc.update("insert into case_status_event (case_record_id, from_status, to_status, occurred_at, actor) values (?, 'ACQUIRED', 'PROCESSING', ?, 'e2e')",
                record.getId(), Timestamp.from(Instant.now().minus(Duration.ofDays(days - 1))));

        return record;
    }

    // 10162026 The overdue-processing card lived in the Summary's Operational Queues section, which was removed. What it listed
    // (late cases, with time blocked by an issue paused) is still computed and covered by CaseTurnaroundServiceTest and shown
    // as a count below.

    @Test
    void theAnalyticsPageShowsTurnaroundAgainstTheTargetWithBlockedTimeKeptApart() {
        acquiredDaysAgo("TRN3", 12);

        Page page = loginAs("e2e-admin");
        page.navigate(url("/analytics"));
        page.locator("#analytics-turnaround").waitFor();

        String text = page.locator("#analytics-turnaround").innerText();

        assertTrue(text.contains("Processed within the target"));
        assertTrue(text.contains("Time spent blocked"));
        assertTrue(text.contains("Overdue now"));
        assertTrue(page.locator("body").innerText().contains("30 operating hour target"));
    }
}
