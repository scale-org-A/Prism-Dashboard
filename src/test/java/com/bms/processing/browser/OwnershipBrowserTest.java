package com.bms.processing.browser;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.options.AriaRole;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Case ownership in a real browser: the Overview shows the responsible organization (from the status) and the assigned operator,
 * Mark Received picks the Prism user who clicked it, and who may assign whom follows the organization that owns the case.
 */
class OwnershipBrowserTest extends AbstractBrowserTest {

    @BeforeEach
    void clean() {
        jdbc.update("delete from case_assignment_event");
        jdbc.update("delete from case_assignment");
    }

    private static Locator overlay(Page page) {
        return page.locator("vaadin-dialog-overlay[opened]").last();
    }

    private static Locator button(Locator scope, String name) {
        return scope.getByRole(AriaRole.BUTTON, new Locator.GetByRoleOptions().setName(name).setExact(true));
    }

    /** Everyone signs in once so that the user directory knows them and they can be chosen. */
    private void introduceEveryone() {
        for (String user : List.of("e2e-prism", "e2e-prism2", "e2e-bms", "e2e-viewer", "e2e-user", "e2e-admin")) {
            loginAs(user).getByText("Summary").first().waitFor();
        }
    }

    private Page patient(String user, CaseRecordEntity record) {
        Page page = loginAs(user);
        page.navigate(url("/manage/patients"));
        page.getByText(record.getPatientLastName()).first().click();
        page.locator("#ownership-panel").waitFor();

        return page;
    }

    private static String teamShown(Page page) {
        return page.locator("#ownership-team-badge").getAttribute("data-team");
    }

    private static boolean assignOffered(Page page) {
        return page.locator("#ownership-assign:visible").count() > 0;
    }

    private static List<String> peopleOffered(Page page) {
        page.locator("#ownership-assign").click();
        overlay(page).getByLabel(java.util.regex.Pattern.compile(" operator$")).click();
        page.getByRole(AriaRole.OPTION).first().waitFor();

        for (int i = 0; i < 25 && page.locator("vaadin-combo-box-item").evaluateAll("els => els.every(e => !(e.label || e.textContent || '').trim())").equals(Boolean.TRUE); i++) {
            page.waitForTimeout(200); // the items fill in after the list opens
        }

        Object labels = page.locator("vaadin-combo-box-item").evaluateAll("els => els.map(e => (e.label || e.textContent || '').trim())");

        return ((List<?>) labels).stream().map(String::valueOf).toList();
    }

    // ------------------------------------------------------------ the organization follows the status

    @Test
    void theOverviewNamesTheResponsibleOrganizationFromTheStatusAndStartsUnassigned() {
        CaseRecordEntity upcoming = seedCase("OWB1", PatientStatus.UPCOMING);
        CaseRecordEntity acquired = seedCase("OWB2", PatientStatus.ACQUIRED);
        CaseRecordEntity processing = seedCase("OWB3", PatientStatus.PROCESSING);
        CaseRecordEntity processed = seedCase("OWB4", PatientStatus.PROCESSED);
        CaseRecordEntity completed = seedCase("OWB5", PatientStatus.COMPLETED);
        jdbc.update("update case_record set processed_date = now(), completed_date = now() where id = ?", completed.getId());

        for (CaseRecordEntity prismCase : List.of(upcoming, acquired, processing)) {
            Page page = patient("e2e-admin", prismCase);
            assertEquals("PRISM", teamShown(page), prismCase.getPatientStatus() + " is Prism's");
            assertTrue(page.locator("#ownership-operator").innerText().contains("Unassigned"), "no operator is picked until someone acts");
        }

        for (CaseRecordEntity bmsCase : List.of(processed, completed)) {
            Page page = patient("e2e-admin", bmsCase);
            assertEquals("BMS", teamShown(page), bmsCase.getPatientStatus() + " is BMS's");
            assertTrue(page.locator("#ownership-operator").innerText().contains("Unassigned"), "BMS is not given an operator automatically");
        }
    }

    // ------------------------------------------------------------ Mark Received picks the person who clicked it

    private Page upcomingFor(String user, String search) {
        Page page = loginAs(user);
        page.navigate(url("/upcoming"));
        page.locator("#upcoming-tabs").waitFor();
        Locator box = page.locator("input[placeholder='Search last name, ID, or site']");
        box.fill(search);
        box.press("Enter");
        page.locator("vaadin-grid[data-filter='" + search.toLowerCase() + "']").waitFor();

        return page;
    }

    private void markReceivedAndWait(Page page, Long caseId) {
        for (int attempt = 0; attempt < 5; attempt++) {
            if (page.locator("vaadin-dialog-overlay[opened]").count() > 0) {
                page.keyboard().press("Escape");
                page.waitForTimeout(300);
            }

            page.locator("vaadin-button.mark-received").first().click();

            for (int i = 0; i < 10; i++) {
                if ("ACQUIRED".equals(jdbc.queryForObject("select patient_status from case_record where id = ?", String.class, caseId))) {
                    return;
                }

                page.waitForTimeout(300);
            }
        }

        throw new AssertionError("Mark Received did not move the case");
    }

    @Test
    void markReceivedAssignsThePrismUserWhoClickedItAndTheOverviewShowsThem() {
        CaseRecordEntity record = seedCase("OWB6", PatientStatus.UPCOMING);
        introduceEveryone();

        Page prism = upcomingFor("e2e-prism", "TestpatientOWB6");
        prism.locator("vaadin-button.mark-received").first().waitFor();
        markReceivedAndWait(prism, record.getId());

        // the follow-up runs just after the status change is committed
        prism.waitForCondition(() -> jdbc.queryForObject("select count(*) from case_assignment where case_record_id = ?", Integer.class, record.getId()) == 1);

        assertEquals(E2eSecurityConfiguration.subjectOf("e2e-prism"),
                jdbc.queryForObject("select owner_user_id from case_assignment where case_record_id = ?", String.class, record.getId()));
        assertEquals("PRISM", jdbc.queryForObject("select team from case_assignment where case_record_id = ?", String.class, record.getId()));
        assertEquals("AUTO_ASSIGNED", jdbc.queryForObject("select event_type from case_assignment_event where case_record_id = ?", String.class, record.getId()));

        Page admin = patient("e2e-admin", record);
        assertTrue(admin.locator("#ownership-operator").innerText().contains("E2E prism"), admin.locator("#ownership-operator").innerText());
        admin.getByText("Ownership history").first().click();
        admin.locator("#ownership-history").getByText("automatically").first().waitFor();
    }

    @Test
    void aPersonOutsidePrismWhoMarksACaseReceivedIsNotMadeItsOperator() {
        CaseRecordEntity record = seedCase("OWB7", PatientStatus.UPCOMING);

        Page user = upcomingFor("e2e-user", "TestpatientOWB7"); // can edit cases, belongs to no organization
        user.locator("vaadin-button.mark-received").first().waitFor();
        markReceivedAndWait(user, record.getId());
        user.waitForTimeout(1500);

        assertEquals(0, jdbc.queryForObject("select count(*) from case_assignment where case_record_id = ?", Integer.class, record.getId()));
        assertNull(jdbc.queryForObject("select max(event_type) from case_assignment_event where case_record_id = ?", String.class, record.getId()));
    }

    // ------------------------------------------------------------ who may assign whom

    @Test
    void onlyThePeopleOfTheResponsibleOrganizationAreOfferedAsOperators() {
        introduceEveryone();
        CaseRecordEntity prismCase = seedCase("OWB8", PatientStatus.PROCESSING);
        CaseRecordEntity bmsCase = seedCase("OWB9", PatientStatus.PROCESSED);

        Page onPrism = patient("e2e-admin", prismCase);
        List<String> prismPeople = peopleOffered(onPrism);
        assertTrue(prismPeople.contains("E2E prism2"), prismPeople.toString());
        assertTrue(prismPeople.contains("E2E prism"), prismPeople.toString());
        assertFalse(prismPeople.contains("E2E bms"), "a BMS person cannot be the Prism operator: " + prismPeople);
        assertFalse(prismPeople.contains("E2E viewer"), "nor a read-only account: " + prismPeople);

        Page onBms = patient("e2e-admin", bmsCase);
        List<String> bmsPeople = peopleOffered(onBms);
        assertTrue(bmsPeople.contains("E2E bms"), bmsPeople.toString());
        assertFalse(bmsPeople.contains("E2E prism2"), "a Prism person cannot be the BMS operator: " + bmsPeople);
    }

    @Test
    void assigningIsOfferedOnlyToTheOrganizationThatOwnsTheCaseAndToAdministrators() {
        introduceEveryone();
        CaseRecordEntity prismCase = seedCase("OWB10", PatientStatus.PROCESSING);
        CaseRecordEntity bmsCase = seedCase("OWB11", PatientStatus.PROCESSED);

        assertTrue(assignOffered(patient("e2e-prism", prismCase)), "Prism staff assign while Prism owns the case");
        assertFalse(assignOffered(patient("e2e-bms", prismCase)), "BMS staff do not");
        assertFalse(assignOffered(patient("e2e-viewer", prismCase)), "a read-only account does not");

        assertFalse(assignOffered(patient("e2e-prism", bmsCase)), "Prism staff do not assign once BMS owns the case");
        assertTrue(assignOffered(patient("e2e-bms", bmsCase)), "BMS staff do");
        assertTrue(assignOffered(patient("e2e-admin", bmsCase)), "administrators can on either side");
        assertTrue(assignOffered(patient("e2e-admin", prismCase)));
    }

    @Test
    void bmsAssignsItsOwnOperatorExplicitly() {
        introduceEveryone();
        CaseRecordEntity record = seedCase("OWB12", PatientStatus.PROCESSED);

        Page page = patient("e2e-bms", record);
        button(page.locator("#ownership-panel"), "Assign…").click();
        overlay(page).getByLabel("BMS operator").fill("E2E bms");
        page.getByRole(AriaRole.OPTION, new Page.GetByRoleOptions().setName("E2E bms")).click();
        button(overlay(page), "Save").click();
        page.getByText("Assignment updated.").first().waitFor();

        assertEquals("BMS", jdbc.queryForObject("select team from case_assignment where case_record_id = ?", String.class, record.getId()));
        assertEquals(E2eSecurityConfiguration.subjectOf("e2e-bms"),
                jdbc.queryForObject("select owner_user_id from case_assignment where case_record_id = ?", String.class, record.getId()));
        assertTrue(page.locator("#ownership-operator").innerText().contains("E2E bms"));
    }

    // ------------------------------------------------------------ history

    @Test
    void aHandOverAppearsInTheOwnershipHistoryWithTheOperatorWhoHeldTheCase() {
        CaseRecordEntity record = seedCase("OWB13", PatientStatus.PROCESSED);
        jdbc.update("insert into case_assignment_event (case_record_id, from_user_id, from_name, to_user_id, to_name, actor, created_at, event_type, from_team, to_team) "
                + "values (?, 'sub-a', 'Alice Example', 'sub-a', 'Alice Example', 'e2e-prism', now() - interval '2 minutes', 'AUTO_ASSIGNED', 'PRISM', 'PRISM')", record.getId());
        jdbc.update("insert into case_assignment_event (case_record_id, from_user_id, from_name, actor, created_at, event_type, from_team, to_team, note) "
                + "values (?, 'sub-a', 'Alice Example', 'e2e-prism', now(), 'TEAM_TRANSFER', 'PRISM', 'BMS', 'Responsibility passed to BMS')", record.getId());

        Page page = patient("e2e-admin", record);
        page.getByText("Ownership history").first().click();

        page.locator("#ownership-history").getByText("Responsibility passed from Prism to BMS").first().waitFor();
        String history = String.join(" | ", page.locator("#ownership-history vaadin-grid-cell-content").allTextContents());

        assertTrue(history.contains("Responsibility passed from Prism to BMS; assignment of Alice Example cleared"), history);
        assertTrue(history.contains("Assigned to Alice Example automatically"), "the earlier history is kept: " + history);
        assertTrue(page.locator("#ownership-operator").innerText().contains("Unassigned"));
    }
}
