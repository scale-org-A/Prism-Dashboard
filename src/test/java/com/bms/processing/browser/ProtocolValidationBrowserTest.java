package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.ProtocolRequirementRepository;
import com.bms.processing.repository.ProtocolRuleRepository;
import com.bms.processing.support.StubHttpServer;
import com.bms.processing.support.StubHttpServer.Response;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

import java.time.Instant;
import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Stage E in a real browser. The "archive" is a loopback HTTP stub that serves synthetic series over QIDO-RS, so the
 * application's real client runs end to end without any real PACS.
 */
@TestPropertySource(properties = "prism.features.protocol-rules.enabled=true")
class ProtocolValidationBrowserTest extends AbstractBrowserTest {

    private static final String STUDY_UID = "1.2.826.0.1.3680043.10.77";

    @Autowired DiscoveredStudyRepository studies;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired ProtocolRuleRepository rules;
    @Autowired ProtocolRequirementRepository requirements;

    private StubHttpServer archive;
    private volatile String seriesBody;
    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() throws Exception {
        for (String table : new String[] {"protocol_validation", "study_series", "protocol_requirement", "protocol_rule", "case_issue",
                "discovered_study", "dicom_discovery_endpoint"}) {
            jdbc.update("delete from " + table);
        }

        jdbc.update("delete from audit_event where event_type like 'PROTOCOL%'");

        archive = new StubHttpServer();
        seriesBody = series(series("1.2.3.1", 1, "SAG T1 MPRAGE"), series("1.2.3.2", 2, "LOCALIZER"));
        archive.respond(r -> Response.json(seriesBody));

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setSiteName("E2E Site");
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setQidoBaseUrl(archive.baseUrl() + "/rs");
        endpoint.setRequestTimeoutSeconds(5);
        endpoint.setCreatedAt(Instant.now());
        endpoint = endpoints.save(endpoint);

        ProtocolRuleEntity rule = new ProtocolRuleEntity();
        rule.setName("Brain MRI");
        rule.setCreatedAt(Instant.now());
        rule.setUpdatedAt(Instant.now());
        rule = rules.save(rule);

        requirement(rule, "T1 anatomical", "*MPRAGE*");
        requirement(rule, "FLAIR", "*FLAIR*");
    }

    @AfterEach
    void tearDown() {
        archive.close();
    }

    private void requirement(ProtocolRuleEntity rule, String name, String pattern) {
        ProtocolRequirementEntity r = new ProtocolRequirementEntity();
        r.setRuleId(rule.getId());
        r.setName(name);
        r.setAttribute(ProtocolAttribute.SERIES_DESCRIPTION);
        r.setPattern(pattern);
        r.setSeverity(RequirementSeverity.BLOCKING);
        requirements.save(r);
    }

    private static String series(String uid, int number, String description) {
        return "{\"0020000E\":{\"vr\":\"UI\",\"Value\":[\"" + uid + "\"]},\"00200011\":{\"vr\":\"IS\",\"Value\":[" + number + "]},"
                + "\"00080060\":{\"vr\":\"CS\",\"Value\":[\"MR\"]},\"0008103E\":{\"vr\":\"LO\",\"Value\":[\"" + description + "\"]}}";
    }

    private static String series(String... items) {
        return "[" + String.join(",", items) + "]";
    }

    private DiscoveredStudyEntity study(StudyReviewStatus status, Long caseId) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setEndpointId(endpoint.getId());
        s.setStudyInstanceUid(STUDY_UID);
        s.setPatientId("TEST-PROTO");
        s.setPatientName("TESTPATIENT^SYNTHETIC");
        s.setAccessionNumber("ACC-PROTO");
        s.setStudyDate(LocalDate.now());
        s.setStudyDescription("MRI BRAIN");
        s.setModalities("MR");
        s.setSeriesCount(2);
        s.setInstanceCount(120);
        s.setFirstSeenAt(Instant.now().minusSeconds(7200));
        s.setLastSeenAt(Instant.now());
        s.setLastChangedAt(Instant.now().minusSeconds(7200));
        s.setCompleteness(StudyCompleteness.STABLE);
        s.setCompletenessBasis("synthetic evidence");
        s.setReviewStatus(status);
        s.setMatchCaseId(caseId);

        return studies.save(s);
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private static boolean appears(Page page, String selector) {
        try {
            page.locator(selector).waitFor(new Locator.WaitForOptions().setTimeout(5_000));

            return true;
        } catch (com.microsoft.playwright.PlaywrightException ex) {
            return false;
        }
    }

    /** Opens the study dialog; the grid may be replaced right after load, so click again if nothing opened. */
    private static void openStudy(Page page) {
        for (int attempt = 0; attempt < 4; attempt++) {
            page.locator("vaadin-button.review-study").first().click();

            try {
                page.waitForSelector("vaadin-dialog-overlay[opened]", new Page.WaitForSelectorOptions().setTimeout(4000));
                return;
            } catch (com.microsoft.playwright.TimeoutError ignored) {
                // try again
            }
        }

        throw new AssertionError("the study dialog did not open");
    }

    private Page openStudyAs(String user) {
        return openStudyAs(user, null);
    }

    /**
     * A study no case accounts for is under "Needs matching" on the Upcoming page; one staff already confirmed is under
     * "Confirmed studies" (its case may be past Upcoming): pass the tab to look in.
     */
    private Page openStudyAs(String user, String tab) {
        Page page = loginAs(user);
        page.navigate(url("/upcoming?state=" + (tab == null ? "NEEDS_MATCHING" : tab)));
        page.locator("#upcoming-tabs").waitFor();
        page.waitForCondition(() -> page.locator("#tab-" + (tab == null ? "NEEDS_MATCHING" : tab)).getAttribute("selected") != null);

        page.locator("vaadin-button.review-study").first().waitFor();
        openStudy(page);

        return page;
    }

    private void checkNow(Page page) {
        page.locator("#protocol-check-now").click();
        page.getByText("Protocol check done.").first().waitFor();
    }

    // ------------------------------------------------------------ the panel

    @Test
    void checkingAStudyShowsWhatWasFoundWhatIsMissingAndWhatTheResultRestsOn() {
        study(StudyReviewStatus.DISCOVERED, null);

        Page page = openStudyAs("e2e-user");
        checkNow(page);

        Locator panel = overlay(page).locator("#protocol-panel");
        panel.getByText("Required series missing").first().waitFor();
        assertTrue(panel.getByText("Detected").count() > 0, "the T1 series was detected");
        assertTrue(panel.getByText("Not found").count() > 0, "the FLAIR series was not");
        assertTrue(panel.locator("#protocol-basis").innerText().contains("does not check images or acquisition parameters"));
        assertTrue(panel.locator("#protocol-basis").innerText().contains("series or protocol names only"), "the basis is stated, never 'verified'");

        panel.locator("#protocol-series").click();
        panel.getByText("LOCALIZER").first().waitFor();

        assertEquals("FAIL", jdbc.queryForObject("select result from protocol_validation", String.class));
        assertEquals("DESCRIPTION_ONLY", jdbc.queryForObject("select evidence from protocol_validation", String.class));
        assertEquals(2, jdbc.queryForObject("select count(*) from study_series", Integer.class));
    }

    @Test
    void aStudyThatHasNotSettledIsNotCheckedAndTheArchiveIsNotAsked() {
        DiscoveredStudyEntity s = study(StudyReviewStatus.DISCOVERED, null);
        jdbc.update("update discovered_study set completeness = 'STABILIZING' where id = ?", s.getId());

        Page page = openStudyAs("e2e-user");
        page.locator("#protocol-check-now").click();

        page.getByText("The study has not settled yet.").first().waitFor();
        assertEquals(0, archive.requests().size(), "nothing was asked of the archive");
        assertEquals(0, jdbc.queryForObject("select count(*) from protocol_validation", Integer.class));
    }

    // ------------------------------------------------------------ issues and overrides

    @Test
    void aFailureOnAConfirmedStudyRaisesAnIssueAndPassingResolvesIt() {
        CaseRecordEntity record = seedCase("PRO1", PatientStatus.ACQUIRED);
        study(StudyReviewStatus.CONFIRMED, record.getId());

        Page page = openStudyAs("e2e-user", "CONFIRMED");
        checkNow(page);

        assertEquals(1, jdbc.queryForObject("select count(*) from case_issue where case_record_id = ? and status = 'ACTIVE' and created_by = 'protocol-validation' and blocking = true",
                Integer.class, record.getId()));

        seriesBody = series(series("1.2.3.1", 1, "SAG T1 MPRAGE"), series("1.2.3.3", 3, "AX FLAIR"));
        checkNow(page);

        overlay(page).locator("#protocol-panel").getByText("Required series detected").first().waitFor();
        assertEquals("RESOLVED", jdbc.queryForObject("select status from case_issue where case_record_id = ?", String.class, record.getId()));
        assertEquals("PASS", jdbc.queryForObject("select result from protocol_validation", String.class));
    }

    @Test
    void acceptingAFailureNeedsAReasonIsAuditedAndResolvesTheIssue() {
        CaseRecordEntity record = seedCase("PRO2", PatientStatus.ACQUIRED);
        study(StudyReviewStatus.CONFIRMED, record.getId());

        Page page = openStudyAs("e2e-user", "CONFIRMED");
        checkNow(page);

        page.locator("#protocol-accept").click();
        overlay(page).locator("#protocol-reason").waitFor();
        overlay(page).getByLabel("Why is this study acceptable?").fill("short");
        page.locator("#protocol-accept-confirm").click();
        page.getByText("Explain why the study is accepted").first().waitFor();
        assertEquals(0, jdbc.queryForObject("select count(*) from protocol_validation where override_by is not null", Integer.class), "a short reason is refused");

        overlay(page).getByLabel("Why is this study acceptable?").fill("FLAIR skipped on purpose: the patient could not stay still");
        page.locator("#protocol-accept-confirm").click();
        page.getByText("Study accepted.").first().waitFor();

        overlay(page).locator("#protocol-panel").getByText("Accepted by e2e-user").first().waitFor();
        assertEquals("FAIL", jdbc.queryForObject("select result from protocol_validation", String.class), "the stored result is not rewritten");
        assertEquals("e2e-user", jdbc.queryForObject("select override_by from protocol_validation", String.class));
        assertEquals("RESOLVED", jdbc.queryForObject("select status from case_issue where case_record_id = ?", String.class, record.getId()));
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'PROTOCOL_OVERRIDE'", Integer.class));
        assertTrue(page.locator("#protocol-clear-override").count() > 0);

        page.locator("#protocol-clear-override").click();
        page.getByText("Acceptance removed.").first().waitFor();
        assertEquals(1, jdbc.queryForObject("select count(*) from case_issue where case_record_id = ? and status = 'ACTIVE'", Integer.class, record.getId()),
                "removing the acceptance brings the issue back");
    }

    // ------------------------------------------------------------ who sees what

    @Test
    void aViewerSeesTheResultButHasNoButtonsToChangeIt() {
        study(StudyReviewStatus.DISCOVERED, null);

        Page staff = openStudyAs("e2e-user");
        checkNow(staff);

        Page viewer = openStudyAs("e2e-viewer");
        overlay(viewer).locator("#protocol-panel").getByText("Required series missing").first().waitFor();

        assertEquals(0, viewer.locator("#protocol-check-now").count());
        assertEquals(0, viewer.locator("#protocol-accept").count());
    }

    @Test
    void theStudyListShowsTheProtocolResultPerStudy() {
        study(StudyReviewStatus.DISCOVERED, null);

        Page page = openStudyAs("e2e-user");
        checkNow(page);
        button(overlay(page), "Close").click();

        page.navigate(url("/upcoming?state=NEEDS_MATCHING"));
        page.locator("vaadin-grid").getByText("Required series missing").first().waitFor();
    }

    // ------------------------------------------------------------ the rules page

    @Test
    void anAdministratorCreatesASiteRuleWithRequirementsButNotARuleForEverySite() {
        jdbc.update("delete from protocol_requirement");
        jdbc.update("delete from protocol_rule");

        Page page = loginAs("e2e-admin");
        page.navigate(url("/manage/protocols"));
        page.locator("#protocol-rule-add").click();

        // a rule for every site (no site) is refused for an administrator
        Locator dialog = overlay(page);
        dialog.getByLabel("Name").fill("Everywhere");
        page.locator("#protocol-rule-save").click();
        page.getByText("Only a system administrator may change a rule that applies to every site.").first().waitFor();
        assertEquals(0, jdbc.queryForObject("select count(*) from protocol_rule", Integer.class));

        dialog.getByLabel("Name").fill("E2E site brain");
        dialog.getByLabel("Site (empty: every site)").fill("E2E Site");
        dialog.getByLabel("Modality (empty: any)").fill("mr");
        page.locator("#protocol-rule-save").click();
        page.getByText("Rule saved. Add its requirements next.").first().waitFor();

        page.locator("#protocol-req-add").waitFor();
        page.locator("#protocol-req-add").click();
        page.locator("#protocol-req-save").waitFor();
        Locator req = page.locator("vaadin-dialog-overlay[opened]").filter(new Locator.FilterOptions().setHas(page.locator("#protocol-req-save")));
        req.getByLabel("Name").fill("T1");
        req.getByLabel("Must match").fill("*MPRAGE*");
        page.locator("#protocol-req-save").click();
        page.getByText("Requirement saved.").first().waitFor();

        assertEquals("E2E Site", jdbc.queryForObject("select site_name from protocol_rule", String.class));
        assertEquals("MR", jdbc.queryForObject("select modality from protocol_rule", String.class));
        assertEquals(2, jdbc.queryForObject("select version from protocol_rule", Integer.class), "adding a requirement raised the version");
        assertEquals("*MPRAGE*", jdbc.queryForObject("select pattern from protocol_requirement", String.class));
    }

    @Test
    void aSystemAdministratorMayCreateARuleForEverySite() {
        jdbc.update("delete from protocol_requirement");
        jdbc.update("delete from protocol_rule");

        Page page = loginAs("e2e-sysadmin");
        page.navigate(url("/manage/protocols"));
        page.locator("#protocol-rule-add").click();
        overlay(page).getByLabel("Name").fill("Everywhere");
        page.locator("#protocol-rule-save").click();
        page.getByText("Rule saved. Add its requirements next.").first().waitFor();

        assertEquals(1, jdbc.queryForObject("select count(*) from protocol_rule where site_name is null", Integer.class));
    }

    @Test
    void ordinaryUsersAndViewersCannotOpenTheRulesPage() {
        for (String who : new String[] {"e2e-user", "e2e-viewer"}) {
            Page page = loginAs(who);
            page.navigate(url("/manage/protocols"));

            assertFalse(appears(page, "#protocol-rule-add"), who + " must not reach the rules page");
        }

        Page admin = loginAs("e2e-admin");
        admin.navigate(url("/manage/protocols"));
        assertTrue(appears(admin, "#protocol-rule-add"));
    }

    @Test
    void switchedOnTheMenuOffersProtocolRulesToAdministratorsAndNotToOrdinaryUsers() {
        Page admin = loginAs("e2e-admin");
        admin.locator("vaadin-side-nav").first().waitFor();
        assertEquals(1, admin.locator("vaadin-side-nav-item[path='manage/protocols']").count(), "an administrator is offered it");

        Page user = loginAs("e2e-user");
        user.locator("vaadin-side-nav").first().waitFor();
        assertEquals(0, user.locator("vaadin-side-nav-item[path='manage/protocols']").count(), "turning the feature on grants nothing");
    }
}
