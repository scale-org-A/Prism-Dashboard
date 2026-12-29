package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.SlaStage;
import com.bms.processing.repository.SlaPolicyRepository;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Stage C in a real browser: tasks, ownership, the SLA dashboard and the operations overview. */
class WorkManagementBrowserTest extends AbstractBrowserTest {

    @Autowired SlaPolicyRepository policies;

    @BeforeEach
    void clean() {
        jdbc.update("delete from case_task_event");
        jdbc.update("delete from case_task");
        jdbc.update("delete from case_assignment_event");
        jdbc.update("delete from case_assignment");
        jdbc.update("delete from sla_policy");
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    /** Signs a user in once so that the user directory knows them and they can be chosen as an assignee. */
    private void introduce(String username) {
        loginAs(username).getByText("Summary").first().waitFor();
    }

    // ------------------------------------------------------------ tasks (global; the patient dialog no longer has a Tasks section)

    @Test
    void aTaskCreatedOnTheTasksPageReachesItsAssigneeAndIsWorkedToCompletion() {
        introduce("e2e-user2");

        Page creator = loginAs("e2e-user");
        creator.navigate(url("/tasks"));
        creator.locator("#tasks-scope").waitFor();

        button(creator.locator("body"), "New task").click();
        Locator dialog = overlay(creator);
        dialog.getByLabel("Title").fill("Chase the intake sheet");
        dialog.getByLabel("Assigned to").fill("user2"); // typing narrows the list: the long directory no longer fits in the dropdown
        creator.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("E2E user2")).click();
        button(dialog, "Create task").click();
        creator.getByText("Task created.").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from case_task where title = 'Chase the intake sheet' and assignee_user_id = ?",
                Integer.class, E2eSecurityConfiguration.subjectOf("e2e-user2")));
        assertEquals("OPEN", jdbc.queryForObject("select status from case_task where title = 'Chase the intake sheet'", String.class));

        // the assignee sees it in Tasks and completes it
        Page assignee = loginAs("e2e-user2");
        assignee.navigate(url("/tasks?scope=mine"));
        assignee.getByText("Chase the intake sheet").first().click();
        button(overlay(assignee), "Complete…").click();
        overlay(assignee).getByLabel("Completion notes (optional)").fill("sheet received");
        button(overlay(assignee), "Confirm").click();
        assignee.getByText("Task updated.").first().waitFor();

        assertEquals("COMPLETED", jdbc.queryForObject("select status from case_task where title = 'Chase the intake sheet'", String.class));
        assertEquals(1, jdbc.queryForObject("select count(*) from case_task_event e join case_task t on t.id = e.task_id where t.title = 'Chase the intake sheet' and e.event_type = 'COMPLETED'",
                Integer.class), "the completion is in the task history");
    }

    @Test
    void anUnrelatedUserCannotCompleteSomeoneElsesTask() {
        introduce("e2e-user2");
        CaseRecordEntity record = seedCase("TSK2", PatientStatus.UPCOMING);
        jdbc.update("insert into case_task (version, title, case_record_id, assignee_user_id, assignee_name, created_by_user_id, created_by_name, priority, status, created_at, updated_at, source_type) "
                        + "values (0, 'Not yours', ?, ?, 'E2E user2', ?, 'E2E user2', 'NORMAL', 'OPEN', now(), now(), 'MANUAL')",
                record.getId(), E2eSecurityConfiguration.subjectOf("e2e-user2"), E2eSecurityConfiguration.subjectOf("e2e-user2"));

        Page other = loginAs("e2e-user");
        other.navigate(url("/tasks?scope=all")); // an individual task is under All; Team lists the tasks made for a team
        other.locator(".task-details[aria-label='Task details: Not yours']").click();
        button(overlay(other), "Complete…").click();
        overlay(other).getByLabel("Completion notes (optional)").fill("trying anyway");
        button(overlay(other), "Confirm").click();

        other.getByText(Pattern.compile("Only an administrator, the person who created the task or its assignee")).first().waitFor();
        assertEquals("OPEN", jdbc.queryForObject("select status from case_task where title = 'Not yours'", String.class));
    }

    @Test
    void overdueTasksAreListedAndAViewerCannotCreateOne() {
        CaseRecordEntity record = seedCase("TSK3", PatientStatus.UPCOMING);
        jdbc.update("insert into case_task (version, title, case_record_id, created_by_user_id, created_by_name, priority, status, due_at, created_at, updated_at, source_type) "
                        + "values (0, 'Long overdue job', ?, 'x', 'someone', 'URGENT', 'OPEN', ?, now(), now(), 'MANUAL')",
                record.getId(), Timestamp.from(Instant.now().minus(Duration.ofDays(2))));

        Page viewer = loginAs("e2e-viewer");
        viewer.navigate(url("/tasks?scope=overdue"));
        viewer.getByText("Long overdue job").first().waitFor();
        assertTrue(viewer.locator("vaadin-button[disabled]").allInnerTexts().contains("New task"), "a viewer cannot start a task");
    }

    // ------------------------------------------------------------ ownership

    @Test
    void aPrismOperatorCanBeAssignedFromThePatientOverview() {
        introduce("e2e-prism2");
        CaseRecordEntity record = seedCase("OWN1", PatientStatus.UPCOMING);

        Page page = loginAs("e2e-prism");
        page.navigate(url("/upcoming"));
        page.getByText("TestpatientOWN1").first().click();
        page.locator("#ownership-panel").waitFor();

        button(overlay(page), "Assign…").click();
        overlay(page).getByLabel("Prism operator").fill("prism2");
        page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("E2E prism2")).click();
        button(overlay(page), "Save").click();
        page.getByText("Assignment updated.").first().waitFor();

        assertEquals(E2eSecurityConfiguration.subjectOf("e2e-prism2"),
                jdbc.queryForObject("select owner_user_id from case_assignment where case_record_id = ?", String.class, record.getId()));
        assertEquals("PRISM", jdbc.queryForObject("select team from case_assignment where case_record_id = ?", String.class, record.getId()));
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where case_record_id = ? and event_type = 'CASE_ASSIGNED'",
                Integer.class, record.getId()));
    }

    // ------------------------------------------------------------ SLA

    private void seedOverdueProcessingCase(String suffix, int hoursAgo) {
        CaseRecordEntity record = seedCase(suffix, PatientStatus.PROCESSING);
        // saving the fixture made the listener record "created just now"; replace it with the history this test describes
        jdbc.update("delete from case_status_event where case_record_id = ?", record.getId());
        jdbc.update("insert into case_status_event (case_record_id, from_status, to_status, occurred_at, actor) values (?, null, 'UPCOMING', ?, 'e2e')",
                record.getId(), Timestamp.from(Instant.now().minus(Duration.ofHours(hoursAgo + 5))));
        jdbc.update("insert into case_status_event (case_record_id, from_status, to_status, occurred_at, actor) values (?, 'UPCOMING', 'PROCESSING', ?, 'e2e')",
                record.getId(), Timestamp.from(Instant.now().minus(Duration.ofHours(hoursAgo))));
    }

    private void globalPolicy(SlaStage stage, int hours) {
        SlaPolicyEntity p = new SlaPolicyEntity();
        p.setName("Processing " + hours + "h");
        p.setStage(stage);
        p.setTargetMinutes(hours * 60);
        p.setClockMode(ClockMode.CALENDAR);
        policies.save(p);
    }

    @Test
    void analyticsIsAdministratorsOnlyAndTheSummaryNoLongerCarriesTheLiveSlaQueue() {
        jdbc.update("delete from case_status_event");
        globalPolicy(SlaStage.PROCESSING, 10);
        seedOverdueProcessingCase("SLA1", 30);

        // 10162026 the Operational Queues section (which held the live overdue list) was removed from the Summary; the
        // rules behind it stay covered by SlaDashboardServiceTest and CaseTurnaroundServiceTest
        Page page = loginAs("e2e-user");
        page.locator(".dashboard-metric-card").first().waitFor();
        assertEquals(0, page.locator("[data-queue='sla-at-risk']").count());
        assertEquals(0, page.getByText("Cases past or approaching their SLA").count());

        // how the operation has performed is for administrators
        Page admin = loginAs("e2e-admin");
        admin.navigate(url("/analytics"));
        admin.locator("#analytics-cards").waitFor();
        assertTrue(admin.locator("body").innerText().contains("Case throughput"));
        assertTrue(admin.locator("body").innerText().contains("Site comparison"));
        assertTrue(admin.locator("body").innerText().contains("Vendor performance"));
        assertTrue(admin.locator("body").innerText().contains("Error trends"));
        assertEquals(0, admin.getByText("TestpatientSLA1").count(), "the live overdue list is not part of the history page");

        Page other = loginAs("e2e-user");
        other.navigate(url("/analytics"));
        other.locator("#page-not-found").waitFor();
    }

    @Test
    void policyManagementFollowsTheScopeRules() {
        Page admin = loginAs("e2e-admin");
        admin.navigate(url("/manage/sla"));
        admin.locator(".prism-page-header").waitFor(); // the explanation is the information button beside the title (PageHeaderBrowserTest reads it)

        // a global policy needs a system administrator
        button(admin.locator("body"), "Add policy").click();
        Locator dialog = overlay(admin);
        dialog.getByLabel("Name").first().fill("Global target");
        dialog.getByLabel("Target (hours)").fill("12");
        button(dialog, "Save").click();
        admin.getByText("Global SLA policies can only be managed by a system administrator").first().waitFor();
        assertEquals(0, policies.count());

        // a site policy is fine for an administrator
        dialog.getByLabel("Site (blank = every site)").fill("E2E Site");
        button(dialog, "Save").click();
        admin.getByText("Policy saved.").first().waitFor();
        assertEquals(1, policies.count());

        Page user = loginAs("e2e-user");
        user.navigate(url("/manage/sla"));
        user.locator("#page-not-found").waitFor(); // a page this account may not open looks like one that does not exist
    }
}
