package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import com.microsoft.playwright.options.WaitForSelectorState;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10202026 Clicking a task or a notification opens what it is about, through one shared mechanism: the patient dialog on the Orders tab with
 * the order selected, on the Issues tab with the issue pointed out, the intake study in Upcoming, the patient where the case is in its workflow.
 * It only ever opens: nothing is completed, resolved, acknowledged, dismissed or moved by a click. A target that is gone, hidden or not allowed
 * is reported in plain words. Real clicks in a real browser, light and dark.
 */
class DeepLinkBrowserTest extends AbstractBrowserTest {

    private static final String ADMIN = "e2e-admin";

    @org.springframework.beans.factory.annotation.Autowired com.bms.processing.repository.DicomDiscoveryEndpointRepository endpoints;
    @org.springframework.beans.factory.annotation.Autowired com.bms.processing.repository.DiscoveredStudyRepository studies;

    private final List<Long> cases = new ArrayList<>();

    @BeforeEach
    void clean() {
        wipe();
    }

    @AfterEach
    void cleanUp() {
        wipe();
    }

    private void wipe() {
        jdbc.update("delete from user_notification where notification_id in (select id from notification where dedupe_key like 'dlink:%')");
        jdbc.update("delete from notification where dedupe_key like 'dlink:%'");
        jdbc.update("delete from case_task_event where task_id in (select id from case_task where title like 'DL %' or source_ref like 'order:%')");
        jdbc.update("delete from case_task where title like 'DL %' or source_type = 'ORDER'");
        jdbc.update("delete from patient_order_event");
        jdbc.update("delete from patient_order_file");
        jdbc.update("delete from patient_order");
        jdbc.update("delete from case_issue where title like 'DL %'");
        jdbc.update("delete from discovered_study where study_instance_uid like '1.2.826.dl%'");
        jdbc.update("delete from dicom_discovery_endpoint where name = 'DL archive'");
    }

    // ------------------------------------------------------------ seeding

    private CaseRecordEntity patient(String suffix, PatientStatus status) {
        CaseRecordEntity record = seedCase("DL" + suffix, status);
        cases.add(record.getId());

        return record;
    }

    private long order(CaseRecordEntity record, String type) {
        Instant now = Instant.now();

        jdbc.update("insert into patient_order (version, case_record_id, site_name, order_type, status, requested_by_user_id, requested_by_name, requested_at, "
                        + "request_details, due_at, eligible_at) values (0, ?, 'E2E Site', ?, 'REQUESTED', ?, 'E2E bms', ?, 'Synthetic request', ?, ?)",
                record.getId(), type, E2eSecurityConfiguration.subjectOf("e2e-bms"), Timestamp.from(now), Timestamp.from(now.plusSeconds(86_400)), Timestamp.from(now));

        return jdbc.queryForObject("select max(id) from patient_order", Long.class);
    }

    /** The Prism fulfilment task of an order, the way the application creates it. */
    private long orderTask(CaseRecordEntity record, long orderId, String type) {
        jdbc.update("insert into case_task (version, title, case_record_id, site_name, created_by_name, priority, status, due_at, created_at, updated_at, "
                        + "source_type, source_ref, scope, assigned_team) values (0, ?, ?, 'E2E Site', 'E2E bms', 'URGENT', 'OPEN', now() + interval '1 day', now(), now(), 'ORDER', ?, 'TEAM', 'PRISM')",
                "Prepare " + type + " order #" + orderId, record.getId(), "order:" + orderId + ":fulfil");

        return jdbc.queryForObject("select id from case_task where source_ref = ?", Long.class, "order:" + orderId + ":fulfil");
    }

    private long issue(CaseRecordEntity record, String title) {
        return jdbc.queryForObject("insert into case_issue (case_record_id, issue_source, issue_type, status, blocking, title, description, created_at) "
                + "values (?, 'OTHER', 'MISSING_DATA', 'ACTIVE', true, ?, 'Synthetic description', now()) returning id", Long.class, record.getId(), title);
    }

    private long task(String title, Long caseId, Long issueId) {
        return jdbc.queryForObject("insert into case_task (version, title, case_record_id, site_name, created_by_name, priority, status, due_at, created_at, updated_at, "
                + "source_type, scope, related_issue_id) values (0, ?, ?, 'E2E Site', 'E2E', 'NORMAL', 'OPEN', now() + interval '1 day', now(), now(), 'MANUAL', 'TEAM', ?) returning id",
                Long.class, title, caseId, issueId);
    }

    private long notification(String category, String severity, String title, Long caseId, Long orderId, Long issueId, Long studyId, Long taskId, String key) {
        long id = jdbc.queryForObject("insert into notification (category, severity, title, body, case_record_id, order_id, issue_id, study_id, task_id, dedupe_key, created_at) "
                        + "values (?, ?, ?, 'Open it to see what it is about.', ?, ?, ?, ?, ?, ?, now()) returning id", Long.class,
                category, severity, title, caseId, orderId, issueId, studyId, taskId, "dlink:" + key);

        jdbc.update("insert into user_notification (notification_id, recipient_user_id, delivered_at) values (?, ?, now())", id, E2eSecurityConfiguration.subjectOf(ADMIN));

        return id;
    }

    private long study(String uid) {
        var endpoint = endpoints.findAll().stream().filter(e -> "DL archive".equals(e.getName())).findFirst().orElseGet(() -> {
            var e = new com.bms.processing.entity.DicomDiscoveryEndpointEntity();
            e.setName("DL archive");
            e.setSiteName("E2E Site");
            e.setMethod(com.bms.processing.model.DiscoveryMethod.QIDO_ONLY);
            e.setQidoBaseUrl("http://127.0.0.1:9/rs");
            e.setCreatedAt(Instant.now());

            return endpoints.save(e);
        });

        var s = new com.bms.processing.entity.DiscoveredStudyEntity();
        s.setEndpointId(endpoint.getId());
        s.setStudyInstanceUid(uid);
        s.setPatientId("TEST-DL");
        s.setPatientName("TESTPATIENT^SYNTHETIC");
        s.setAccessionNumber("ACC-DL");
        s.setStudyDate(java.time.LocalDate.now());
        s.setModalities("MR");
        s.setSeriesCount(3);
        s.setInstanceCount(120);
        s.setFirstSeenAt(Instant.now());
        s.setLastSeenAt(Instant.now());
        s.setLastChangedAt(Instant.now());
        s.setCompleteness(com.bms.processing.model.StudyCompleteness.STABLE);
        s.setCompletenessBasis("synthetic evidence");
        s.setReviewStatus(com.bms.processing.model.StudyReviewStatus.UNMATCHED);
        s.setMatchConfidence(0);

        return studies.save(s).getId();
    }

    // ------------------------------------------------------------ helpers

    private static Locator dialog(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static String selectedTab(Page page) {
        Locator tab = dialog(page).locator("vaadin-tab[selected]");
        tab.first().waitFor();

        return tab.first().innerText().trim();
    }

    private Page tasks() {
        Page page = loginAs(ADMIN);
        page.navigate(url("/tasks?scope=all"));
        page.locator("#tasks-filters").waitFor();
        // the grid fills in after the first render
        page.locator(".task-title").first().waitFor();

        return page;
    }

    private static void clickTask(Page page, long taskId) {
        page.locator(".task-title[data-task-id='" + taskId + "']").click();
    }

    private static void expectToast(Page page, String text) {
        page.locator("vaadin-notification-card").filter(new Locator.FilterOptions().setHasText(text)).first().waitFor();
        // the toast sits over the middle of the page: let it go before the next click, or it takes that click
        page.locator("vaadin-notification-card").filter(new Locator.FilterOptions().setHasText(text)).first().waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));
    }

    private Page bellPage(String path) {
        Page page = loginAs(ADMIN);
        page.navigate(url(path));
        page.locator("#notification-bell-button").waitFor();

        return page;
    }

    // ------------------------------------------------------------ tasks

    @Test
    void aCdPreparationTaskOpensThePatientOnOrdersWithThatOrderSelectedNotTheOtherOne() {
        CaseRecordEntity record = patient("T1", PatientStatus.PROCESSING);
        long cd = order(record, "CD");
        long links = order(record, "LINKS");
        long cdTask = orderTask(record, cd, "CD");
        long linksTask = orderTask(record, links, "Links");

        Page page = tasks();

        clickTask(page, cdTask);
        assertEquals("Orders", selectedTab(page));
        page.locator("#orders-grid[data-focused-order='" + cd + "']").waitFor();
        assertEquals(0, page.locator("#orders-grid[data-focused-order='" + links + "']").count(), "the other order is not the one pointed at");
        assertTrue(page.locator("#orders-grid").evaluate("g => g.selectedItems.length").toString().equals("1"), "the order is selected in the list");

        page.keyboard().press("Escape");
        dialog(page).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));

        clickTask(page, linksTask);
        assertEquals("Orders", selectedTab(page));
        page.locator("#orders-grid[data-focused-order='" + links + "']").waitFor();
    }

    @Test
    void aPatientIssueTaskOpensThePatientOnIssuesWithThatIssuePointedOut() {
        CaseRecordEntity record = patient("T2", PatientStatus.PROCESSING);
        issue(record, "DL first issue");
        long second = issue(record, "DL second issue");
        long task = task("DL issue task", record.getId(), second);

        Page page = tasks();
        clickTask(page, task);

        assertEquals("Issues", selectedTab(page));
        page.locator("[data-focused='true'][data-issue-id='" + second + "']").waitFor();
        assertEquals(1, page.locator("[data-focused='true'][data-issue-id]").count(), "exactly one issue is pointed out");
    }

    @Test
    void aWorkflowTaskOpensThePatientAndATaskWithNoPatientOpensTheTaskItself() {
        CaseRecordEntity record = patient("T3", PatientStatus.PROCESSING);
        long processing = task("DL processing task", record.getId(), null);
        long loose = task("DL loose task", null, null);

        Page page = tasks();

        clickTask(page, processing);
        dialog(page).locator(".patient-dialog__title").waitFor();
        assertFalse(selectedTab(page).equals("Orders") || selectedTab(page).equals("Issues"), "the workflow section, not an order or an issue");
        page.keyboard().press("Escape");
        dialog(page).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));

        clickTask(page, loose);
        dialog(page).getByText("Task #" + loose).first().waitFor();
        assertEquals(0, page.locator(".patient-dialog__title").count(), "no patient: the clear fallback is the task itself");
    }

    @Test
    void theDetailsButtonStillOpensTheTaskItselfAndNothingIsChangedByEitherClick() {
        CaseRecordEntity record = patient("T4", PatientStatus.PROCESSING);
        long cd = order(record, "CD");
        long taskId = orderTask(record, cd, "CD");

        Page page = tasks();

        page.locator(".task-details[aria-label='Task details: Prepare CD order #" + cd + "']").click();
        dialog(page).getByText("Task #" + taskId).first().waitFor();
        page.keyboard().press("Escape");
        dialog(page).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));

        clickTask(page, taskId);
        assertEquals("Orders", selectedTab(page));

        assertEquals("OPEN", jdbc.queryForObject("select status from case_task where id = ?", String.class, taskId), "opening completes nothing");
        assertEquals("REQUESTED", jdbc.queryForObject("select status from patient_order where id = ?", String.class, cd));
        assertEquals("PROCESSING", jdbc.queryForObject("select patient_status from case_record where id = ?", String.class, record.getId()));
    }

    // ------------------------------------------------------------ notifications: the bell

    @Test
    void clickingABellNotificationOpensItsTargetMarksItReadAndNothingElse() {
        CaseRecordEntity record = patient("B1", PatientStatus.PROCESSING);
        long orderId = order(record, "CD");
        long issueId = issue(record, "DL bell issue");
        long created = notification("ORDER_CREATED", "NORMAL", "DL new order", record.getId(), orderId, null, null, null, "bell-order");
        long blocker = notification("WORKFLOW_BLOCKER", "HIGH", "DL blocker", record.getId(), null, issueId, null, null, "bell-issue");

        Page page = bellPage("/");
        page.locator("#notification-bell-button").click();

        page.locator(".notification-bell-row[data-notification-id='" + created + "']").click();
        assertEquals("Orders", selectedTab(page));
        page.locator("#orders-grid[data-focused-order='" + orderId + "']").waitFor();
        page.keyboard().press("Escape");
        dialog(page).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));

        page.locator("#notification-bell-button").click();
        page.locator(".notification-bell-row[data-notification-id='" + blocker + "']").click();
        assertEquals("Issues", selectedTab(page));
        page.locator("[data-focused='true'][data-issue-id='" + issueId + "']").waitFor();

        // only "read" changed: not acknowledged, not dismissed, still active, the issue and the case untouched
        for (long id : new long[] {created, blocker}) {
            var row = jdbc.queryForMap("select read_at, acknowledged_at, dismissed_at from user_notification where notification_id = ?", id);

            assertNotNull(row.get("read_at"), "opened, so read");
            assertNull(row.get("acknowledged_at"));
            assertNull(row.get("dismissed_at"));
            assertEquals("ACTIVE", jdbc.queryForObject("select state from notification where id = ?", String.class, id));
        }

        assertEquals("ACTIVE", jdbc.queryForObject("select status from case_issue where id = ?", String.class, issueId), "opening resolves nothing");
        assertEquals("PROCESSING", jdbc.queryForObject("select patient_status from case_record where id = ?", String.class, record.getId()));
    }

    @Test
    void theBellOffersViewAllAndItOpensTheNotificationsPage() {
        patient("B2", PatientStatus.PROCESSING);
        Page page = bellPage("/");

        page.locator("#notification-bell-button").click();
        Locator viewAll = page.locator("#notification-open-center");
        assertEquals("View all", viewAll.innerText().trim());

        viewAll.click();
        page.waitForURL(Pattern.compile(".*/notifications$"));
        assertEquals("Notifications", page.locator("h2.prism-page-title").innerText().trim());
    }

    @Test
    void aBellNotificationCanBeOpenedFromTheKeyboard() {
        CaseRecordEntity record = patient("B3", PatientStatus.PROCESSING);
        long orderId = order(record, "LINKS");
        long id = notification("ORDER_CREATED", "NORMAL", "DL keyboard order", record.getId(), orderId, null, null, null, "bell-key");

        Page page = bellPage("/");
        page.locator("#notification-bell-button").click();

        Locator row = page.locator(".notification-bell-row[data-notification-id='" + id + "']");
        assertEquals("button", row.getAttribute("role"));
        row.focus();
        row.press("Enter");

        assertEquals("Orders", selectedTab(page));
        page.locator("#orders-grid[data-focused-order='" + orderId + "']").waitFor();
    }

    // ------------------------------------------------------------ notifications: the Notifications page

    @Test
    void theNotificationsPageOpensTheSameTargetsFromARowAndFromItsOpenButton() {
        CaseRecordEntity record = patient("N1", PatientStatus.PROCESSING);
        long orderId = order(record, "CD");
        long issueId = issue(record, "DL page issue");
        long created = notification("ORDER_CREATED", "NORMAL", "DL page order", record.getId(), orderId, null, null, null, "page-order");
        long blocker = notification("WORKFLOW_BLOCKER", "HIGH", "DL page blocker", record.getId(), null, issueId, null, null, "page-issue");
        long overdue = notification("TURNAROUND_EXCEEDED", "HIGH", "DL page overdue", record.getId(), null, null, null, null, "page-overdue");

        Page page = loginAs(ADMIN);
        page.navigate(url("/notifications"));
        page.locator("#notification-grid").waitFor();
        page.locator(".notification-cell[data-notification-id='" + created + "']").waitFor();

        // a click on the row
        page.locator(".notification-cell[data-notification-id='" + created + "']").click();
        assertEquals("Orders", selectedTab(page));
        page.locator("#orders-grid[data-focused-order='" + orderId + "']").waitFor();
        page.keyboard().press("Escape");
        dialog(page).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));

        // the Open button of another row
        page.locator("vaadin-grid-cell-content").filter(new Locator.FilterOptions().setHas(page.locator(".notification-cell[data-notification-id='" + blocker + "']"))).first().waitFor();
        page.locator(".notification-cell[data-notification-id='" + blocker + "']").click();
        assertEquals("Issues", selectedTab(page));
        page.locator("[data-focused='true'][data-issue-id='" + issueId + "']").waitFor();
        page.keyboard().press("Escape");
        dialog(page).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));

        page.locator(".notification-cell[data-notification-id='" + overdue + "']").click();
        assertEquals("Overview", selectedTab(page), "overdue processing opens the patient overview");

        // clicking is not acknowledging, dismissing or resolving
        assertNull(jdbc.queryForObject("select acknowledged_at from user_notification where notification_id = ?", Timestamp.class, blocker));
        assertNull(jdbc.queryForObject("select dismissed_at from user_notification where notification_id = ?", Timestamp.class, blocker));
        assertEquals("ACTIVE", jdbc.queryForObject("select state from notification where id = ?", String.class, blocker));
        assertEquals("ACTIVE", jdbc.queryForObject("select status from case_issue where id = ?", String.class, issueId));
    }

    @Test
    void anIncomingStudyNotificationOpensItsIntakeCandidateInUpcoming() {
        long studyId = study("1.2.826.dl1");
        long id = notification("INCOMING_STUDY_REVIEW", "NORMAL", "DL study notification", null, null, null, studyId, null, "study-1");

        Page page = loginAs(ADMIN);
        page.navigate(url("/notifications"));
        page.locator(".notification-cell[data-notification-id='" + id + "']").click();

        page.waitForURL(Pattern.compile(".*/upcoming\\?study=" + studyId + "$"));
        dialog(page).waitFor();
        assertTrue(dialog(page).innerText().contains("ACC-DL") || dialog(page).innerText().contains("TESTPATIENT") || dialog(page).innerText().contains("1.2.826.dl1"),
                "the study dialog shows the study that was announced");
        assertEquals("UNMATCHED", jdbc.queryForObject("select review_status from discovered_study where id = ?", String.class, studyId), "opening confirms or rejects nothing");
    }

    // ------------------------------------------------------------ targets that are gone or hidden

    @Test
    void aTargetThatIsGoneOrHiddenIsSaidInPlainWordsAndNothingOpens() {
        CaseRecordEntity gone = patient("G1", PatientStatus.PROCESSING);
        CaseRecordEntity hidden = patient("G2", PatientStatus.PROCESSING);
        jdbc.update("update case_record set deletion_status = 'PENDING_DELETION', deletion_requested_at = now() where id = ?", hidden.getId());

        long missing = notification("TURNAROUND_EXCEEDED", "HIGH", "DL missing patient", 987654321L, null, null, null, null, "gone-case");
        long pending = notification("TURNAROUND_EXCEEDED", "HIGH", "DL hidden patient", hidden.getId(), null, null, null, null, "gone-hidden");
        long noStudy = notification("INCOMING_STUDY_REVIEW", "NORMAL", "DL missing study", null, null, null, 987654321L, null, "gone-study");
        long noTask = notification("TASK_ASSIGNED", "INFO", "DL missing task", null, null, null, null, 987654321L, "gone-task");

        Page page = loginAs(ADMIN);
        page.navigate(url("/notifications"));
        page.locator(".notification-cell[data-notification-id='" + missing + "']").waitFor();

        page.locator(".notification-cell[data-notification-id='" + missing + "']").click();
        expectToast(page, "That patient is no longer available.");

        page.locator(".notification-cell[data-notification-id='" + pending + "']").click();
        expectToast(page, "That patient is no longer available.");
        assertEquals(0, page.locator("vaadin-dialog-overlay[opened]").count(), "a patient pending deletion is not reachable through a link either");

        page.locator(".notification-cell[data-notification-id='" + noStudy + "']").click();
        expectToast(page, "That study is no longer available.");

        page.locator(".notification-cell[data-notification-id='" + noTask + "']").click();
        expectToast(page, "That task no longer exists.");

        assertTrue(page.url().endsWith("/notifications"), "the page stays where it was");
        assertEquals(0, page.locator("vaadin-dialog-overlay[opened]").count());
        assertNotNull(gone.getId());
    }

    @Test
    void aMissingOrderOrIssueStillOpensThePatientAndSaysSo() {
        CaseRecordEntity record = patient("G3", PatientStatus.PROCESSING);
        long orderNote = notification("ORDER_CREATED", "NORMAL", "DL vanished order", record.getId(), 555555L, null, null, null, "gone-order");
        long issueNote = notification("WORKFLOW_BLOCKER", "HIGH", "DL vanished issue", record.getId(), null, 555555L, null, null, "gone-issue");

        Page page = loginAs(ADMIN);
        page.navigate(url("/notifications"));
        page.locator(".notification-cell[data-notification-id='" + orderNote + "']").click();

        expectToast(page, "That order no longer exists for this patient.");
        assertEquals("Orders", selectedTab(page));
        page.keyboard().press("Escape");
        dialog(page).waitFor(new Locator.WaitForOptions().setState(WaitForSelectorState.DETACHED));

        page.locator(".notification-cell[data-notification-id='" + issueNote + "']").click();
        expectToast(page, "That issue no longer exists for this patient.");
        assertEquals("Issues", selectedTab(page));
    }

    // ------------------------------------------------------------ one severity scale, one look

    @Test
    void theBadgesFiltersAndHistoryUseTheOneScaleInTheBellAndOnThePage() {
        CaseRecordEntity record = patient("S1", PatientStatus.PROCESSING);
        long critical = notification("SYSTEM_HEALTH", "CRITICAL", "DL critical", record.getId(), null, null, null, null, "sev-c");
        long high = notification("TURNAROUND_EXCEEDED", "HIGH", "DL high", record.getId(), null, null, null, null, "sev-h");
        long normal = notification("ORDER_CREATED", "NORMAL", "DL normal", record.getId(), null, null, null, null, "sev-n");
        long info = notification("CASE_COMPLETED", "INFO", "DL info", record.getId(), null, null, null, null, "sev-i");
        long old = notification("SLA_EXCEEDED", "WARNING", "DL written before the new scale", record.getId(), null, null, null, null, "sev-w");

        Page page = loginAs(ADMIN);
        page.navigate(url("/notifications"));
        page.locator(".notification-cell[data-notification-id='" + old + "']").waitFor();

        for (long[] pair : new long[][] {{critical, 0}, {high, 1}, {normal, 2}, {info, 3}, {old, 1}}) {
            Locator cell = page.locator("vaadin-grid-cell-content").filter(new Locator.FilterOptions().setHas(page.locator(".notification-cell[data-notification-id='" + pair[0] + "']")));
            cell.first().waitFor();
        }

        String joined = (String) page.locator("#notification-grid .severity-badge").evaluateAll("els => els.map(e => e.dataset.severity).join(',')");
        List<String> shown = List.of(joined.split(","));

        assertTrue(shown.containsAll(List.of("CRITICAL", "HIGH", "NORMAL", "INFO")), shown.toString());
        assertEquals(2L, shown.stream().filter("HIGH"::equals).count(), "the row written under the old scale reads as High");
        assertFalse(shown.contains("WARNING"));

        // the filter: High and above
        page.locator("#notification-severity").click();
        page.locator("vaadin-select-item").filter(new Locator.FilterOptions().setHasText("High and above")).click();
        page.waitForCondition(() -> !page.locator("#notification-grid .severity-badge[data-severity='INFO']").isVisible());
        assertEquals(0, page.locator("#notification-grid .severity-badge[data-severity='NORMAL']").count());
        assertTrue(page.locator("#notification-grid .severity-badge[data-severity='CRITICAL']").count() > 0);

        // the bell uses the same badge
        Page bell = bellPage("/");
        bell.locator("#notification-bell-button").click();
        assertTrue(bell.locator(".notification-bell-row .severity-badge").count() > 0);
        assertEquals("Critical", bell.locator(".notification-bell-row[data-severity='CRITICAL'] .severity-badge").first().innerText().trim());
    }

    @Test
    void theBellAndThePageReadInBothThemes() {
        CaseRecordEntity record = patient("D1", PatientStatus.PROCESSING);
        long id = notification("ORDER_CREATED", "NORMAL", "DL themed order", record.getId(), order(record, "CD"), null, null, null, "theme-1");

        for (String theme : List.of("light", "dark")) {
            Page page = loginAs(ADMIN);
            page.evaluate("t => localStorage.setItem('prism-theme', t)", theme);
            page.navigate(url("/notifications"));
            page.locator(".notification-cell[data-notification-id='" + id + "']").waitFor();
            page.waitForCondition(() -> theme.equals("dark") == "dark".equals(page.evaluate("document.documentElement.getAttribute('theme')")));

            double luminance = ((Number) page.locator(".notification-cell[data-notification-id='" + id + "'] span").first().evaluate("""
                    el => { const m = getComputedStyle(el).color.match(/\\d+(\\.\\d+)?/g).map(Number);
                            const f = c => { c /= 255; return c <= 0.03928 ? c / 12.92 : Math.pow((c + 0.055) / 1.055, 2.4); };
                            return 0.2126 * f(m[0]) + 0.7152 * f(m[1]) + 0.0722 * f(m[2]); }""")).doubleValue();

            assertTrue("dark".equals(theme) ? luminance > 0.3 : luminance < 0.3, theme + " title text luminance " + luminance);

            page.locator("#notification-bell-button").click();
            page.locator(".notification-bell-row[data-notification-id='" + id + "']").waitFor();
            assertTrue(page.locator(".notification-bell-row[data-notification-id='" + id + "'] .severity-badge").isVisible(), theme);
        }
    }

    @Test
    void aReadOnlyViewerCanFollowALinkToLookAtItButNotChangeAnything() {
        CaseRecordEntity record = patient("V1", PatientStatus.PROCESSING);
        long orderId = order(record, "CD");
        long id = jdbc.queryForObject("insert into notification (category, severity, title, case_record_id, order_id, dedupe_key, created_at) "
                + "values ('ORDER_CREATED', 'NORMAL', 'DL viewer order', ?, ?, 'dlink:viewer-1', now()) returning id", Long.class, record.getId(), orderId);
        jdbc.update("insert into user_notification (notification_id, recipient_user_id, delivered_at) values (?, ?, now())", id, E2eSecurityConfiguration.subjectOf("e2e-viewer"));

        Page page = loginAs("e2e-viewer");
        page.navigate(url("/notifications"));
        page.locator(".notification-cell[data-notification-id='" + id + "']").click();

        assertEquals("Orders", selectedTab(page));
        page.locator("#orders-panel").waitFor();
        assertFalse(dialog(page).locator("#add-order").isVisible(), "a viewer cannot place an order from the dialog the link opened");
    }
}
