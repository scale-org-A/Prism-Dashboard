package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.support.StubHttpServer;
import com.bms.processing.support.StubHttpServer.Response;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.time.Instant;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Phase 2.1 stage B in a real browser: PACS discovery inside the Upcoming page. The five states are tabs, a study that exists
 * in the archive is never treated as verified, staff verify patient, study and completeness before Mark Received, studies no
 * case accounts for can be matched or made into a case, and a stub archive drives the real poller end to end.
 */
class UpcomingDiscoveryBrowserTest extends AbstractBrowserTest {

    @Autowired DiscoveredStudyRepository studies;
    @Autowired DicomDiscoveryEndpointRepository endpoints;

    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void cleanAndSeedEndpoint() {
        jdbc.update("delete from discovered_study");
        jdbc.update("delete from dicom_discovery_endpoint");

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setSiteName("E2E Site");
        endpoint.setMethod(DiscoveryMethod.QIDO_ONLY);
        endpoint.setQidoBaseUrl("http://127.0.0.1:9/rs");
        endpoint.setCreatedAt(Instant.now());
        endpoint = endpoints.save(endpoint);
    }

    // ------------------------------------------------------------ helpers

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    private DiscoveredStudyEntity study(String uid, String patientId, StudyCompleteness completeness, StudyReviewStatus status, Long caseId) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setEndpointId(endpoint.getId());
        s.setStudyInstanceUid(uid);
        s.setPatientId(patientId);
        s.setPatientName("TESTPATIENT^SYNTHETIC");
        s.setAccessionNumber("ACC-" + uid);
        s.setStudyDate(LocalDate.now());
        s.setModalities("MR");
        s.setSeriesCount(3);
        s.setInstanceCount(120);
        s.setFirstSeenAt(Instant.now());
        s.setLastSeenAt(Instant.now());
        s.setLastChangedAt(Instant.now());
        s.setCompleteness(completeness);
        s.setCompletenessBasis("synthetic evidence");
        s.setReviewStatus(status);
        s.setMatchCaseId(caseId);
        s.setMatchConfidence(caseId == null ? 0 : 78);
        s.setMatchEvidence("PATIENT_ID: matches\nNAME: matches\nBIRTH_DATE: matches");
        return studies.save(s);
    }

    private String caseStatus(Long id) {
        return jdbc.queryForObject("select patient_status from case_record where id = ?", String.class, id);
    }

    /** Opens Upcoming narrowed to one patient, so the other tests' cases in the shared database do not get in the way. */
    private Page upcomingFor(String user, String search) {
        Page page = loginAs(user);
        page.navigate(url("/upcoming"));
        page.locator("#upcoming-tabs").waitFor();
        Locator box = page.locator("input[placeholder='Search last name, ID, or site']");
        box.fill(search);
        box.press("Enter"); // the search applies on Enter or when the field loses focus
        page.locator("vaadin-grid[data-filter='" + search.toLowerCase() + "']").waitFor(); // the grid shows the filtered rows

        return page;
    }

    private static void openTab(Page page, String state) {
        page.locator("#tab-" + state).click();
        page.waitForCondition(() -> page.locator("#tab-" + state).getAttribute("selected") != null);
        page.locator("vaadin-grid[data-tab='tab-" + state + "']").waitFor(); // and the grid now lists that tab
    }

    private static Locator markReceived(Page page) {
        return page.locator("vaadin-button.mark-received").first();
    }


    /**
     * A click on a row component the grid has just replaced is lost, or falls through to the row and opens the case dialog.
     * Close whatever opened by accident so the next attempt is not blocked.
     */
    private static void closeStrayDialog(Page page) {
        if (page.locator("vaadin-dialog-overlay[opened]").count() > 0) {
            page.keyboard().press("Escape");
            page.waitForTimeout(300);
        }
    }

    /** Clicks Mark Received until the case moves, trying again when the click did not land. */
    private void markReceivedAndWait(Page page, Long caseId) {
        for (int attempt = 0; attempt < 5; attempt++) {
            closeStrayDialog(page);
            markReceived(page).click();

            for (int i = 0; i < 10; i++) {
                if ("ACQUIRED".equals(caseStatus(caseId))) {
                    return;
                }

                page.waitForTimeout(300);
            }
        }

        throw new AssertionError("Mark Received did not move the case");
    }

    /** Opens the study dialog (not the case dialog), trying again when the grid replaced the row under the click. */
    private static void reviewStudy(Page page) {
        for (int attempt = 0; attempt < 5; attempt++) {
            closeStrayDialog(page);
            page.locator("vaadin-button.review-study").first().click();

            try {
                page.waitForSelector("vaadin-dialog-overlay[opened]", new Page.WaitForSelectorOptions().setTimeout(4000));

                if (overlay(page).innerText().contains("Incoming study")) {
                    return;
                }
            } catch (com.microsoft.playwright.TimeoutError ignored) {
                // try again
            }
        }

        throw new AssertionError("the study dialog did not open");
    }

    private static void tick(Page page, String... ids) {
        for (String id : ids) {
            Locator box = page.locator("vaadin-checkbox#" + id);
            box.locator("label").click(); // the host is full width: its centre can be empty space beside a short label
            page.waitForTimeout(400);
            assertTrue(Boolean.TRUE.equals(box.evaluate("e => e.checked")), id + " is ticked: " + box.evaluate("e => JSON.stringify({checked: e.checked, disabled: e.disabled, "
                    + "readonly: e.readonly, rect: e.getBoundingClientRect().toJSON(), html: e.outerHTML.slice(0, 200)})"));
        }
    }

    // ------------------------------------------------------------ the states

    @Test
    void theFiveStatesAreTabsWithCountsAndAStudyThatMerelyExistsIsNotVerified() {
        seedCase("ST1", PatientStatus.UPCOMING); // made by hand
        CaseRecordEntity found = seedCase("ST2", PatientStatus.UPCOMING);
        study("1.2.826.9101", "TEST-ST2", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, found.getId());
        study("1.2.826.9102", "TEST-NOCASE", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED, null);

        Page page = loginAs("e2e-user");
        page.navigate(url("/upcoming"));
        page.locator("#upcoming-tabs").waitFor();

        for (String label : new String[] {"Manually created, awaiting images", "Images discovered, awaiting verification", "Needs matching",
                "Incomplete or problematic study", "Ready to mark received", "Dismissed studies"}) {
            assertTrue(page.locator("#upcoming-tabs").innerText().contains(label), label);
        }

        assertTrue(page.locator("#tab-AWAITING_VERIFICATION").innerText().contains("(1)"), page.locator("#tab-AWAITING_VERIFICATION").innerText());
        assertTrue(page.locator("#tab-NEEDS_MATCHING").innerText().contains("(1)"));
        assertTrue(page.locator("#tab-READY").innerText().contains("(0)"), "settled and matched is still not ready: nobody verified it");
    }

    @Test
    void aCaseWithADiscoveredStudyCannotBeMarkedReceivedUntilTheStudyIsVerified() {
        CaseRecordEntity record = seedCase("GATE1", PatientStatus.UPCOMING);
        study("1.2.826.9103", "TEST-GATE1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        Page page = upcomingFor("e2e-user", "TestpatientGATE1");
        openTab(page, "AWAITING_VERIFICATION");
        page.locator("vaadin-button.mark-received").first().waitFor();

        assertTrue(markReceived(page).isDisabled(), "Mark Received is unavailable while the study is unverified");
        assertEquals("UPCOMING", caseStatus(record.getId()));
    }

    @Test
    void aCaseNoStudyRefersToCanStillBeMarkedReceivedAsBefore() {
        CaseRecordEntity record = seedCase("MAN1", PatientStatus.UPCOMING);

        Page page = upcomingFor("e2e-user", "TestpatientMAN1");
        markReceived(page).waitFor();
        assertFalse(markReceived(page).isDisabled());

        markReceivedAndWait(page, record.getId());
    }

    // ------------------------------------------------------------ verification

    @Test
    void staffVerifyPatientStudyAndImagesAndMarkTheCaseReceivedInOneStep() {
        CaseRecordEntity record = seedCase("INC1", PatientStatus.UPCOMING);
        DiscoveredStudyEntity s = study("1.2.826.9001", "TEST-INC1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        Page page = upcomingFor("e2e-user", "TestpatientINC1");
        reviewStudy(page);

        Locator dialog = overlay(page);
        dialog.getByText("synthetic evidence").first().waitFor();
        assertTrue(dialog.innerText().contains("PATIENT_ID: matches"), "the evidence behind the suggestion is shown");
        assertTrue(dialog.locator("#verification-status").innerText().contains("Patient: not verified"));

        // nothing is ticked: the service refuses and says what is missing
        button(dialog, "Confirm and mark acquired").click();
        page.getByText(Pattern.compile("Confirm that the patient in the study")).first().waitFor();
        assertEquals("UPCOMING", caseStatus(record.getId()));

        tick(page, "verify-identity");
        button(overlay(page), "Confirm and mark acquired").click();
        page.getByText(Pattern.compile("Confirm that this is the study ordered")).first().waitFor();

        tick(page, "verify-association");
        button(overlay(page), "Confirm and mark acquired").click();
        page.getByText(Pattern.compile("Confirm that all images of the study have arrived")).first().waitFor();
        assertEquals("UPCOMING", caseStatus(record.getId()), "two of three confirmations are not enough");

        tick(page, "verify-completeness");
        button(overlay(page), "Confirm and mark acquired").click();
        page.getByText("Study verified and linked, and the case marked acquired.").first().waitFor();

        assertEquals("ACQUIRED", caseStatus(record.getId()));
        assertEquals("1.2.826.9001", jdbc.queryForObject("select study_instance_uid from case_record where id = ?", String.class, record.getId()));
        var row = jdbc.queryForMap("select review_status, identity_verified, association_verified, completeness_verified, verified_by from discovered_study where id = ?", s.getId());
        assertEquals("CONFIRMED", row.get("review_status"));
        assertEquals(Boolean.TRUE, row.get("identity_verified"));
        assertEquals(Boolean.TRUE, row.get("association_verified"));
        assertEquals(Boolean.TRUE, row.get("completeness_verified"));
        assertEquals("e2e-user", row.get("verified_by"));
    }

    @Test
    void verifyingInStepsMovesTheCaseThroughTheStatesToReadyAndThenMarkReceivedWorks() {
        CaseRecordEntity record = seedCase("STEP1", PatientStatus.UPCOMING);
        study("1.2.826.9201", "TEST-STEP1", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        Page page = upcomingFor("e2e-user", "TestpatientSTEP1");
        reviewStudy(page);
        tick(page, "verify-identity", "verify-association");
        button(overlay(page), "Confirm association").click();
        page.getByText("Study verified and linked to the case.").first().waitFor();

        // patient and study are verified, the images are not: still waiting
        assertEquals("UPCOMING", caseStatus(record.getId()));
        assertTrue(page.locator("#tab-AWAITING_VERIFICATION").innerText().contains("(1)"));
        openTab(page, "AWAITING_VERIFICATION");
        page.locator("vaadin-button.mark-received").first().waitFor();
        assertTrue(markReceived(page).isDisabled());

        reviewStudy(page);
        button(overlay(page), "Confirm completeness").click();
        page.getByText("Completeness verified.").first().waitFor();

        page.waitForCondition(() -> page.locator("#tab-READY").innerText().contains("(1)"));
        openTab(page, "READY");
        page.locator("vaadin-button.mark-received").first().waitFor();
        assertFalse(markReceived(page).isDisabled(), "verified: Mark Received is available");

        markReceivedAndWait(page, record.getId());
    }

    @Test
    void anUnsettledStudyNeedsAWrittenReasonToConfirmCompleteness() {
        CaseRecordEntity record = seedCase("INC2", PatientStatus.UPCOMING);
        study("1.2.826.9002", "TEST-INC2", StudyCompleteness.STABILIZING, StudyReviewStatus.MATCHED, record.getId());

        Page page = upcomingFor("e2e-user", "TestpatientINC2");
        reviewStudy(page);

        Locator dialog = overlay(page);
        assertTrue(dialog.innerText().contains("Prism cannot know from the archive that every image has arrived"),
                "completeness is labelled as unverified");

        tick(page, "verify-identity", "verify-association", "verify-completeness");
        button(dialog, "Confirm and mark acquired").click();
        page.getByText(Pattern.compile("not known to be complete")).first().waitFor();

        assertEquals("UPCOMING", caseStatus(record.getId()), "the case did not move");
        assertNull(jdbc.queryForObject("select study_instance_uid from case_record where id = ?", String.class, record.getId()),
                "and no link was kept");

        overlay(page).getByLabel(Pattern.compile("Why confirm completeness")).fill("Site confirmed by phone that all series were sent");
        button(overlay(page), "Confirm and mark acquired").click();
        page.getByText("Study verified and linked, and the case marked acquired.").first().waitFor();

        assertEquals("ACQUIRED", caseStatus(record.getId()));
        assertEquals("Site confirmed by phone that all series were sent",
                jdbc.queryForObject("select verification_note from discovered_study", String.class), "the reason is on record");
    }

    @Test
    void conflictingStudiesAreProblemsAndNeedAReasonToConfirm() {
        CaseRecordEntity record = seedCase("INC4", PatientStatus.UPCOMING);
        DiscoveredStudyEntity s = study("1.2.826.9004", "TEST-INC4", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED, record.getId());
        s.setDemographicMismatch(true);
        studies.save(s);

        Page page = upcomingFor("e2e-user", "TestpatientINC4");
        assertTrue(page.locator("#tab-PROBLEM").innerText().contains("(1)"));
        openTab(page, "PROBLEM");
        page.locator("vaadin-button.review-study").first().waitFor();
        assertTrue(markReceived(page).isDisabled());

        reviewStudy(page);
        tick(page, "verify-identity", "verify-association");
        button(overlay(page), "Confirm association").click();
        page.getByText(Pattern.compile("Record why you are confirming")).first().waitFor();
        assertNull(jdbc.queryForObject("select study_instance_uid from case_record where id = ?", String.class, record.getId()));
    }

    @Test
    void aViewerSeesTheStatesAndTheEvidenceButCannotVerifyOrMarkReceived() {
        CaseRecordEntity record = seedCase("INC3", PatientStatus.UPCOMING);
        study("1.2.826.9003", "TEST-INC3", StudyCompleteness.STABLE, StudyReviewStatus.MATCHED, record.getId());

        Page page = upcomingFor("e2e-viewer", "TestpatientINC3");
        openTab(page, "AWAITING_VERIFICATION");
        reviewStudy(page);

        Locator dialog = overlay(page);
        dialog.getByText("Verification").first().waitFor();

        assertEquals(0, page.locator("vaadin-checkbox#verify-identity").count(), "no verification controls for a viewer");
        assertEquals(0, button(dialog, "Confirm association").count());
        assertEquals(0, button(dialog, "Confirm and mark acquired").count());
        assertEquals(0, button(dialog, "Dismiss…").count());
        assertEquals(1, button(dialog, "Open case").count());
    }

    // ------------------------------------------------------------ needs matching

    @Test
    void aStudyNoCaseAccountsForNeedsMatchingAndStaffCanMakeTheCaseFromIt() {
        study("1.2.826.9301", "TEST-NEW1", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED, null);
        int casesBefore = jdbc.queryForObject("select count(*) from case_record", Integer.class);

        Page page = loginAs("e2e-user");
        page.navigate(url("/upcoming"));
        page.locator("#upcoming-tabs").waitFor();
        assertTrue(page.locator("#tab-NEEDS_MATCHING").innerText().contains("(1)"));

        openTab(page, "NEEDS_MATCHING");
        page.locator("vaadin-button.review-study").first().waitFor();
        reviewStudy(page);

        button(overlay(page), "Create case from study").click();
        page.getByText("Upcoming case created from the study.").first().waitFor();

        assertEquals(casesBefore + 1, jdbc.queryForObject("select count(*) from case_record", Integer.class));
        var created = jdbc.queryForMap("select id, patient_status, patient_last_name from case_record where patient_id = 'TEST-NEW1'");
        assertEquals("UPCOMING", created.get("patient_status"));
        assertEquals("TESTPATIENT", created.get("patient_last_name"));
        assertEquals(created.get("id"), jdbc.queryForObject("select created_case_id from discovered_study", Long.class));

        // it moved: no longer needs matching, now waiting for verification
        page.waitForCondition(() -> page.locator("#tab-NEEDS_MATCHING").innerText().contains("(0)"));
        assertTrue(page.locator("#tab-AWAITING_VERIFICATION").innerText().contains("(1)"));
    }

    @Test
    void dismissedStudiesCanBeReopenedFromTheirOwnTab() {
        study("1.2.826.9401", "TEST-DIS1", StudyCompleteness.STABLE, StudyReviewStatus.DISMISSED, null);

        Page page = loginAs("e2e-user");
        page.navigate(url("/upcoming"));
        page.locator("#upcoming-tabs").waitFor();
        openTab(page, "DISMISSED");

        page.locator("vaadin-button.review-study").first().waitFor();
        reviewStudy(page);
        button(overlay(page), "Reopen").click();
        page.getByText("Study reopened.").first().waitFor();

        assertFalse("DISMISSED".equals(jdbc.queryForObject("select review_status from discovered_study", String.class)));
    }

    // ------------------------------------------------------------ old addresses

    @Test
    void theOldIncomingStudiesAddressAndTheQueueLinksLandOnTheRightTab() {
        study("1.2.826.9501", "TEST-RED1", StudyCompleteness.STABLE, StudyReviewStatus.REVIEW_REQUIRED, null);

        Page page = loginAs("e2e-user");
        page.navigate(url("/incoming-studies"));
        page.locator("#upcoming-tabs").waitFor();
        page.waitForURL(u -> java.net.URI.create(u).getPath().equals("/upcoming"));

        page.navigate(url("/upcoming?state=NEEDS_MATCHING"));
        page.locator("#upcoming-tabs").waitFor();
        page.waitForCondition(() -> page.locator("#tab-NEEDS_MATCHING").getAttribute("selected") != null);
    }

    // ------------------------------------------------------------ discovery end to end against a stub archive

    private static String qidoJson(String uid, String patientId) {
        String today = DateTimeFormatter.BASIC_ISO_DATE.format(LocalDate.now());

        return "[{\"0020000D\":{\"vr\":\"UI\",\"Value\":[\"" + uid + "\"]},"
                + "\"00100020\":{\"vr\":\"LO\",\"Value\":[\"" + patientId + "\"]},"
                + "\"00100010\":{\"vr\":\"PN\",\"Value\":[{\"Alphabetic\":\"STUBPATIENT^SYNTHETIC\"}]},"
                + "\"00100030\":{\"vr\":\"DA\",\"Value\":[\"19800101\"]},"
                + "\"00100040\":{\"vr\":\"CS\",\"Value\":[\"F\"]},"
                + "\"00080020\":{\"vr\":\"DA\",\"Value\":[\"" + today + "\"]},"
                + "\"00080061\":{\"vr\":\"CS\",\"Value\":[\"MR\"]},"
                + "\"00201206\":{\"vr\":\"IS\",\"Value\":[3]},\"00201208\":{\"vr\":\"IS\",\"Value\":[120]}}]";
    }

    @Test
    void pollingAStubArchiveCreatesOneUpcomingCaseThatStaffThenVerify() throws Exception {
        try (StubHttpServer archive = new StubHttpServer()) {
            String json = qidoJson("1.2.826.7777", "TEST-POLL1");
            archive.respond(r -> r.query().contains("offset=0") ? Response.json(json) : Response.status(204));

            endpoint.setQidoBaseUrl(archive.baseUrl() + "/rs");
            endpoint.setEnabled(true);
            endpoints.save(endpoint);
            int casesBefore = jdbc.queryForObject("select count(*) from case_record", Integer.class);

            Page sys = loginAs("e2e-sysadmin");
            sys.navigate(url("/manage/discovery"));
            sys.getByText("Synthetic archive").first().waitFor();

            button(sys.locator("body"), "Poll now").first().click();
            sys.getByText(Pattern.compile("Listed \\d+ day\\(s\\): 1 new")).first().waitFor();

            assertEquals(1, studies.count());
            DiscoveredStudyEntity found = studies.findAll().get(0);
            assertEquals("1.2.826.7777", found.getStudyInstanceUid());
            assertEquals(StudyCompleteness.STABILIZING, found.getCompleteness(), "a new study is never assumed complete");
            assertEquals(StudyReviewStatus.MATCHED, found.getReviewStatus(), "matched to the case the poller made, awaiting staff");
            assertNotNull(found.getCreatedCaseId());
            assertEquals("SYSTEM", found.getCaseCreatedBy());
            assertFalse(found.isFullyVerified());

            assertEquals(casesBefore + 1, jdbc.queryForObject("select count(*) from case_record", Integer.class));
            assertEquals("UPCOMING", caseStatus(found.getCreatedCaseId()), "discovery itself never moves a case");
            assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'CASE_AUTO_CREATED' and case_record_id = ?",
                    Integer.class, found.getCreatedCaseId()), "the automatic creation is audited");

            // polling again finds the same study: no second case, no second study
            button(sys.locator("body"), "Poll now").first().click();
            sys.waitForTimeout(1500);
            assertEquals(1, studies.count());
            assertEquals(casesBefore + 1, jdbc.queryForObject("select count(*) from case_record", Integer.class), "repeated polling creates nothing");

            // staff find it on Upcoming, waiting for verification, and cannot mark it received yet
            Page staff = upcomingFor("e2e-user", "STUBPATIENT");
            openTab(staff, "AWAITING_VERIFICATION");
            staff.locator("vaadin-button.mark-received").first().waitFor();
            assertTrue(markReceived(staff).isDisabled());
        }
    }

    @Test
    void pollingAStubArchiveMatchesAnExistingCaseInsteadOfMakingANewOne() throws Exception {
        CaseRecordEntity record = seedCase("POLL2", PatientStatus.UPCOMING);
        jdbc.update("update case_record set patient_last_name = 'STUBPATIENT', patient_first_name = 'SYNTHETIC', patient_id = 'TEST-POLL2', "
                        + "date_of_birth = '1980-01-01', sex = 'F', date_scanned = ? where id = ?",
                java.sql.Date.valueOf(LocalDate.now()), record.getId());
        int casesBefore = jdbc.queryForObject("select count(*) from case_record", Integer.class);

        try (StubHttpServer archive = new StubHttpServer()) {
            String json = qidoJson("1.2.826.7778", "TEST-POLL2");
            archive.respond(r -> r.query().contains("offset=0") ? Response.json(json) : Response.status(204));

            endpoint.setQidoBaseUrl(archive.baseUrl() + "/rs");
            endpoint.setEnabled(true);
            endpoints.save(endpoint);

            Page sys = loginAs("e2e-sysadmin");
            sys.navigate(url("/manage/discovery"));
            sys.getByText("Synthetic archive").first().waitFor();
            button(sys.locator("body"), "Poll now").first().click();
            sys.getByText(Pattern.compile("Listed \\d+ day\\(s\\): 1 new")).first().waitFor();

            DiscoveredStudyEntity found = studies.findAll().get(0);
            assertEquals(StudyReviewStatus.MATCHED, found.getReviewStatus());
            assertEquals(record.getId(), found.getMatchCaseId());
            assertNull(found.getCreatedCaseId(), "no case was made: one already existed");
            assertEquals(casesBefore, jdbc.queryForObject("select count(*) from case_record", Integer.class));
            assertEquals("UPCOMING", caseStatus(record.getId()), "discovery itself never moves a case");
        }
    }

    // ------------------------------------------------------------ configuration and its access rules

    @Test
    void discoveryConfigurationIsOnlyForSystemAdministratorsAndRejectsUnsafeValues() {
        Page admin = loginAs("e2e-admin");
        admin.navigate(url("/manage/discovery"));
        admin.locator("#page-not-found").waitFor(); // a page this account may not open looks like one that does not exist

        Page sys = loginAs("e2e-sysadmin");
        sys.navigate(url("/manage/discovery"));
        sys.getByText("Study Discovery").first().waitFor();

        button(sys.locator("body"), "Add archive").click();
        Locator dialog = overlay(sys);
        dialog.getByLabel("Name").first().fill("Unsafe archive");
        dialog.getByLabel("DICOMweb base URL").fill("http://169.254.169.254/latest");
        dialog.getByLabel("Authentication").first().click();
        sys.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("BASIC")).click();
        dialog.getByLabel("Credential variable name").fill("PRISM_DB_PASSWORD");
        button(dialog, "Save").click();

        dialog.getByText(Pattern.compile("Link-local addresses")).first().waitFor();
        assertTrue(dialog.innerText().contains("PRISM_DISCOVERY_"), "an existing server secret cannot be chosen as a credential");
        assertEquals(1, endpoints.count(), "nothing was saved");

        assertTrue(dialog.locator("vaadin-checkbox#endpoint-auto-create").getAttribute("checked") != null, "creating cases is on by default");
        dialog.locator("vaadin-checkbox#endpoint-auto-create").click();

        dialog.getByLabel("DICOMweb base URL").fill("http://127.0.0.1:9/rs");
        dialog.getByLabel("Credential variable name").fill("PRISM_DISCOVERY_E2E");
        button(dialog, "Save").click();
        sys.getByText("Archive saved.").first().waitFor();

        DicomDiscoveryEndpointEntity saved = endpoints.findAllByOrderByNameAsc().stream()
                .filter(e -> "Unsafe archive".equals(e.getName())).findFirst().orElseThrow();
        assertFalse(saved.isEnabled(), "a new archive starts disabled");
        assertFalse(saved.isAutoCreateCases(), "and the administrator switched case creation off");
        assertEquals("PRISM_DISCOVERY_E2E", saved.getQidoCredentialEnv());
        assertNotNull(saved.getCreatedAt());
    }
}
