package com.bms.processing.browser;

import com.bms.processing.keycloak.KeycloakAdminException;
import com.bms.processing.keycloak.KeycloakAdminException.Kind;
import com.microsoft.playwright.Locator;
import com.microsoft.playwright.Page;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 10192026 Creating a person in a real browser: organization and role are chosen up front, the email option really means what it says,
 * every step reports separately, a half-finished account is finished rather than created twice, and an organization is changed with a
 * confirmation. Keycloak is the in-memory stand-in ({@link FakeKeycloakAdminClient}); nothing leaves this machine.
 */
class UserOnboardingBrowserTest extends AbstractBrowserTest {

    @Autowired FakeKeycloakAdminClient keycloak;

    @BeforeEach
    void realmWithAWorkingMailServer() {
        keycloak.reset();
        keycloak.configured = true;
        jdbc.update("delete from audit_event where event_type like 'KEYCLOAK_%'");
    }

    @AfterEach
    void putTheStandInBack() {
        keycloak.reset();
    }

    // ------------------------------------------------------------------ helpers

    private Page usersPage(String who) {
        Page page = loginAs(who);
        page.navigate(url("/manage/users"));
        page.locator("#user-new").waitFor();

        return page;
    }

    private static Locator field(Page page, String id) {
        return page.locator("#" + id + " input");
    }

    private static List<String> offeredOrganizations(Page page) {
        page.locator("#user-org vaadin-radio-button").first().waitFor();

        return page.locator("#user-org vaadin-radio-button").allInnerTexts().stream().map(String::trim).toList();
    }

    private static void chooseOrganization(Page page, String organization) {
        page.locator("#user-org vaadin-radio-button").filter(new Locator.FilterOptions().setHasText(organization)).click();
    }

    private static void chooseRole(Page page, String role) {
        page.locator("#user-role").click();
        page.locator("vaadin-select-item").filter(new Locator.FilterOptions().setHasText(Pattern.compile("^\\s*" + role + "\\s*$"))).click();
    }

    private static void fillPerson(Page page, String username) {
        field(page, "user-username").fill(username);
        field(page, "user-email").fill(username + "@example.test");
        field(page, "user-first").fill("Casey");
        field(page, "user-last").fill("Tester");
    }

    private static void setEmailOption(Page page, boolean wanted) {
        Locator box = page.locator("#user-send-email input");

        if (box.isChecked() != wanted) {
            page.locator("#user-send-email").click();
        }

        assertEquals(wanted, box.isChecked());
    }

    private static String status(Page page, String step) {
        return page.locator("#user-setup-result [data-step=" + step + "]").getAttribute("data-status");
    }

    private static String stepText(Page page, String step) {
        return page.locator("#user-setup-result [data-step=" + step + "]").innerText();
    }

    private void waitForResult(Page page) {
        page.locator("#user-setup-result").waitFor();
    }

    // ------------------------------------------------------------------ required fields

    @Test
    void anOrganizationAndARoleMustBeChosenBeforeAnythingIsSent() {
        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();
        fillPerson(page, "needs.choices");

        page.locator("#user-create").click();

        page.getByText("Choose PRISM or BMS.").first().waitFor();
        page.getByText("Choose an application role.").first().waitFor();
        assertEquals(0, keycloak.count("needs.choices"), "no account without an organization or a role");

        // the choices are exactly the two organizations; there is no way to pick "none"
        List<String> offered = offeredOrganizations(page);
        assertEquals(List.of("PRISM", "BMS"), offered);
    }

    // ------------------------------------------------------------------ the happy path, without the email

    @Test
    void anAccountIsCreatedInTheChosenOrganizationWithNoEmailAndNothingEmailDependentOnIt() {
        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();

        fillPerson(page, "manual.password");
        chooseOrganization(page, "BMS");
        chooseRole(page, "USER");
        setEmailOption(page, false);

        page.locator("#user-create").click();
        waitForResult(page);

        assertEquals("DONE", status(page, "ACCOUNT"));
        assertEquals("SKIPPED", status(page, "REQUIRED_ACTIONS"));
        assertEquals("DONE", status(page, "ROLE"));
        assertEquals("DONE", status(page, "ORGANIZATION"));
        assertEquals("SKIPPED", status(page, "EMAIL"));
        assertTrue(page.getByText("Account created").first().isVisible());

        var created = keycloak.find("manual.password").orElseThrow();
        assertEquals(Set.of("/BMS"), keycloak.groupPathsOf(created.id()), "in exactly the chosen organization");
        assertEquals(Set.of("USER"), keycloak.roleNamesOf(created.id()));
        assertEquals(0, keycloak.emailsSent(), "unticking the option sends no email");
        assertTrue(keycloak.requiredActionsOf(created.id()).isEmpty(), "no required action, so no email-dependent step at sign-in");
        assertEquals(Boolean.FALSE, keycloak.emailVerifiedOf(created.id()), "the address is not marked verified");
    }

    @Test
    void theNewPersonAppearsInTheTableAtOnce() {
        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();

        fillPerson(page, "shows.up");
        chooseOrganization(page, "PRISM");
        chooseRole(page, "VIEWER");
        setEmailOption(page, false);
        page.locator("#user-create").click();
        waitForResult(page);

        page.locator("vaadin-grid").getByText("shows.up").first().waitFor();
    }

    @Test
    void ticksTheEmailOptionSendsOneEmail() {
        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();

        fillPerson(page, "wants.email");
        chooseOrganization(page, "PRISM");
        chooseRole(page, "USER");
        setEmailOption(page, true);
        page.locator("#user-create").click();
        waitForResult(page);

        assertEquals("DONE", status(page, "EMAIL"));
        assertEquals(1, keycloak.emailsSent());
    }

    // ------------------------------------------------------------------ partial success and retry

    @Test
    void aFailureAfterTheAccountExistsIsPartialSuccessTheTableShowsItAndRetryDoesNotDuplicateIt() {
        keycloak.failOn("addUserRealmRoles", new KeycloakAdminException(Kind.FORBIDDEN,
                "Prism's Keycloak service account is not permitted to do that. Check its realm-management roles."));

        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();
        fillPerson(page, "half.done");
        chooseOrganization(page, "PRISM");
        chooseRole(page, "USER");
        setEmailOption(page, true);
        page.locator("#user-create").click();
        waitForResult(page);

        assertEquals("DONE", status(page, "ACCOUNT"));
        assertEquals("FAILED", status(page, "ROLE"));
        assertTrue(stepText(page, "ROLE").contains("realm-management"));
        assertEquals("DONE", status(page, "ORGANIZATION"), "the other steps are reported on their own");
        assertEquals("HELD", status(page, "EMAIL"));
        assertTrue(page.getByText("Do not create it again").first().isVisible());
        assertEquals(0, keycloak.emailsSent());

        // the table already has the account, before the administrator closes anything
        page.locator("vaadin-grid").getByText("half.done").first().waitFor();

        // the administrator fixes the service account's roles and retries
        keycloak.clearFailures();
        page.locator("#user-retry").click();
        page.waitForCondition(() -> "DONE".equals(page.locator("#user-setup-result [data-step=ROLE]").getAttribute("data-status")));

        assertEquals("DONE", status(page, "EMAIL"));
        assertEquals(1, keycloak.count("half.done"), "one account, not two");
        assertEquals(1, keycloak.emailsSent());
        assertEquals(0, page.locator("#user-retry").count(), "nothing left to retry");
        assertEquals(Set.of("USER"), keycloak.roleNamesOf(keycloak.find("half.done").orElseThrow().id()));
    }

    @Test
    void aMissingMailServerIsAnEmailProblemNotAnAccountProblem() {
        keycloak.failOn("sendActionsEmail", new KeycloakAdminException(Kind.EMAIL_DELIVERY,
                "Keycloak could not send the email. Its mail server is not configured or did not accept the message."));

        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();
        fillPerson(page, "no.smtp");
        chooseOrganization(page, "PRISM");
        chooseRole(page, "USER");
        setEmailOption(page, true);
        page.locator("#user-create").click();
        waitForResult(page);

        assertEquals("DONE", status(page, "ACCOUNT"));
        assertEquals("DONE", status(page, "ROLE"));
        assertEquals("DONE", status(page, "ORGANIZATION"));
        assertEquals("FAILED", status(page, "EMAIL"));
        assertTrue(stepText(page, "EMAIL").contains("mail server"));
        assertTrue(stepText(page, "EMAIL").contains("The account itself is fine"));
        assertEquals(1, keycloak.count("no.smtp"));
    }

    @Test
    void doubleClickingCreateMakesOneAccount() {
        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();
        fillPerson(page, "double.click");
        chooseOrganization(page, "BMS");
        chooseRole(page, "USER");
        setEmailOption(page, false);

        page.locator("#user-create").dblclick();
        waitForResult(page);
        page.waitForTimeout(500);

        assertEquals(1, keycloak.count("double.click"));
    }

    @Test
    void anExistingAccountNameIsRefusedAsADuplicateWithAnExplanation() {
        keycloak.seedUser("already.here", "already@example.test", true, "g-prism", "USER");

        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();
        fillPerson(page, "already.here");
        chooseOrganization(page, "PRISM");
        chooseRole(page, "USER");
        page.locator("#user-create").click();

        page.getByText("already exists").first().waitFor();
        assertEquals(1, keycloak.count("already.here"));
        assertEquals(0, page.locator("#user-setup-result").count());
    }

    // ------------------------------------------------------------------ changing the organization later

    private Page detailOf(Page page, String username) {
        page.locator("vaadin-grid").getByText(username).first().click();
        page.locator("#user-org-current").waitFor();

        return page;
    }

    @Test
    void changingAnOrganizationAsksForConfirmationAndOnlyThenMovesThePerson() {
        keycloak.seedUser("mover", "mover@example.test", true, "g-prism", "USER");
        Page page = usersPage("e2e-admin");

        detailOf(page, "mover");
        assertTrue(page.locator("#user-org-current").innerText().contains("PRISM"));

        page.locator("#user-org-select vaadin-radio-button").filter(new Locator.FilterOptions().setHasText("BMS")).click();
        page.locator("#user-org-change").click();

        page.locator("vaadin-confirm-dialog-overlay[opened]").waitFor();
        assertTrue(page.locator("vaadin-confirm-dialog-overlay[opened]").innerText().contains("audit log"));
        assertEquals(Set.of("/PRISM"), keycloak.groupPathsOf(keycloak.find("mover").orElseThrow().id()), "nothing changes before the confirmation");

        // cancelling leaves the person where they were
        page.locator("vaadin-confirm-dialog-overlay[opened] [slot=cancel-button]").click();
        page.waitForCondition(() -> page.locator("vaadin-confirm-dialog-overlay[opened]").count() == 0);
        assertEquals(Set.of("/PRISM"), keycloak.groupPathsOf(keycloak.find("mover").orElseThrow().id()));

        page.locator("#user-org-change").click();
        page.locator("vaadin-confirm-dialog-overlay[opened] [slot=confirm-button]").click();
        page.waitForCondition(() -> page.locator("#user-org-current").innerText().contains("BMS"));

        assertEquals(Set.of("/BMS"), keycloak.groupPathsOf(keycloak.find("mover").orElseThrow().id()), "in one organization, never both");
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'KEYCLOAK_ORGANIZATION_CHANGED' "
                + "and old_value = 'PRISM' and new_value = 'BMS'", Integer.class), "the change is audited with before and after");
    }

    @Test
    void theGenericGroupListNeverOffersTheOrganizationGroups() {
        keycloak.seedUser("grouped", "grouped@example.test", true, "g-prism", "USER");
        Page page = usersPage("e2e-admin");

        detailOf(page, "grouped");

        String groups = (String) page.evaluate("""
                () => [...document.querySelectorAll('vaadin-checkbox-group')].filter(g => g.label === 'Other groups')
                      .map(g => g.textContent).join('|')
                """);
        assertTrue(groups.contains("/Lab"), groups);
        assertFalse(groups.contains("/PRISM"), "organization membership has one door: " + groups);
        assertFalse(groups.contains("/BMS"), groups);
    }

    @Test
    void anUnverifiedAddressIsVisibleOnTheAccountBecauseItIsWhatMakesSignInAskForEmail() {
        keycloak.seedUser("unverified", "unverified@example.test", false, "g-prism", "USER");
        Page page = usersPage("e2e-admin");

        detailOf(page, "unverified");

        assertTrue(page.locator("#user-email-verified").innerText().contains("Email not verified"));
    }

    // ------------------------------------------------------------------ the email option and the old warnings

    @Test
    void theEmailOptionStartsUntickedAndNoMailServerNoticeIsShown() {
        Page page = usersPage("e2e-admin");
        page.locator("#user-new").click();
        page.locator("#user-email-note").waitFor();

        assertFalse(page.locator("#user-send-email input").isChecked(), "email onboarding is available but asked for");
        assertEquals("No email is sent.", page.locator("#user-email-note").innerText().trim());
        assertEquals(0, page.locator("#user-onboarding-warnings").count());
        String dialogText = page.locator("vaadin-dialog-overlay[opened]").innerText();
        assertFalse(dialogText.contains("mail server"), dialogText);
        assertFalse(dialogText.contains("dev-mark-email-verified"), dialogText);

        page.locator("#user-send-email").click();
        page.waitForCondition(() -> page.locator("#user-email-note").innerText().contains("emails the person"));
    }

    // ------------------------------------------------------------------ temporary passwords

    private static final String GOOD = "Temp-Pass-4821";

    private static void openSetPassword(Page page, String username) {
        page.locator("vaadin-grid").getByText(username).first().click();
        page.locator("#user-org-current").waitFor();
        page.locator("#user-set-temp-password").click();
        page.locator("#user-pw-new").waitFor();
    }

    private static void typePasswords(Page page, String first, String second) {
        page.locator("#user-pw-new input").fill(first);
        page.locator("#user-pw-confirm input").fill(second);
    }

    @Test
    void aSystemAdministratorSetsATemporaryPasswordAndNothingIsSentOrKept() {
        String id = keycloak.seedUser("needs.reset", "nr@example.test", true, "g-prism", "USER");
        Page page = usersPage("e2e-sysonly");

        openSetPassword(page, "needs.reset");

        // typed twice, hidden until asked for (the show control appears once there is something to show)
        page.locator("#user-pw-new input").fill(GOOD);
        assertEquals("password", page.locator("#user-pw-new input").getAttribute("type"));
        page.locator("#user-pw-new [part=reveal-button]").click(new Locator.ClickOptions().setForce(true));
        assertEquals("text", page.locator("#user-pw-new input").getAttribute("type"), "the show control reveals what was typed");
        page.locator("#user-pw-new [part=reveal-button]").click(new Locator.ClickOptions().setForce(true));
        assertEquals("password", page.locator("#user-pw-new input").getAttribute("type"));

        // a mismatch is caught before anything is sent
        typePasswords(page, GOOD, GOOD + "x");
        page.locator("#user-pw-set").click();
        page.getByText("The two passwords do not match.").first().waitFor();
        assertEquals(null, keycloak.passwordOf(id));

        // Prism's own minimum
        typePasswords(page, "short1", "short1");
        page.locator("#user-pw-set").click();
        page.getByText("must be at least 8 characters").first().waitFor();
        assertEquals(null, keycloak.passwordOf(id));

        // Keycloak stays authoritative: its refusal is shown, nothing is set, and the fields are emptied
        typePasswords(page, "NoDigitsHere", "NoDigitsHere");
        page.locator("#user-pw-set").click();
        page.getByText("numerical digits").first().waitFor();
        assertEquals(null, keycloak.passwordOf(id));
        assertEquals("", page.locator("#user-pw-new input").inputValue(), "a refused password is not left on the screen");

        // accepted
        typePasswords(page, GOOD, GOOD);
        page.locator("#user-pw-set").click();
        page.getByText("Temporary password set for needs.reset").first().waitFor();
        page.waitForCondition(() -> page.locator("#user-pw-new").count() == 0);

        assertEquals(GOOD, keycloak.passwordOf(id));
        assertEquals(Boolean.TRUE, keycloak.passwordWasTemporary(id), "Keycloak requires a change at next sign-in");
        assertEquals(0, keycloak.emailsSent(), "setting a password sends no email");

        // audited, without the password
        assertEquals(1, jdbc.queryForObject("select count(*) from audit_event where event_type = 'KEYCLOAK_PASSWORD_SET_TEMPORARY'", Integer.class));
        assertEquals(0, jdbc.queryForObject("select count(*) from audit_event where message like ? or old_value like ? or new_value like ?",
                Integer.class, "%Temp-Pass%", "%Temp-Pass%", "%Temp-Pass%"), "the password is nowhere in the audit trail");
    }

    @Test
    void theControlIsAlwaysOnThePageButOnlyUsableBySystemAdministrators() {
        keycloak.seedUser("not.for.admin", "nfa@example.test", true, "g-prism", "USER");
        Page admin = usersPage("e2e-admin");

        admin.locator("vaadin-grid").getByText("not.for.admin").first().click();
        admin.locator("#user-org-current").waitFor();
        // 10202026 not hidden: an administrator who is not a system administrator sees it switched off, with the reason
        assertTrue(admin.locator("#user-set-temp-password").isVisible(), "the action is discoverable");
        assertTrue(admin.locator("#user-set-temp-password").isDisabled(), "but an administrator who is not a system administrator cannot use it");
        assertTrue(admin.locator("#user-password-note").innerText().contains("system administrators"));
        assertEquals("false", admin.locator("[data-action=SET_TEMPORARY_PASSWORD]").getAttribute("data-available"));

        Page sys = usersPage("e2e-sysonly");
        sys.locator("vaadin-grid").getByText("not.for.admin").first().click();
        sys.locator("#user-org-current").waitFor();
        assertTrue(sys.locator("#user-set-temp-password").isVisible());
        assertTrue(sys.locator("#user-set-temp-password").isEnabled());
        assertEquals("true", sys.locator("[data-action=SET_TEMPORARY_PASSWORD]").getAttribute("data-available"));
    }

    @Test
    void theAccountPageIsOrganizedIntoNamedSections() {
        keycloak.seedUser("sectioned", "sec@example.test", true, "g-prism", "USER");
        Page page = usersPage("e2e-sysonly");

        page.locator("vaadin-grid").getByText("sectioned").first().click();
        page.locator("#user-org-current").waitFor();

        List<String> titles = page.locator(".user-section__title").allInnerTexts().stream().map(String::trim).toList();
        assertEquals(List.of("Profile and organization", "Application roles", "Account status",
                "Credentials and password management", "Available administrative actions"), titles);

        // the credentials section holds both password routes, side by side
        assertTrue(page.locator("#user-section-credentials #user-set-temp-password").isVisible());
        assertTrue(page.locator("#user-section-credentials #user-send-reset").isVisible());
        assertTrue(page.locator("#user-section-status #user-toggle-enabled").isVisible());
    }

    @Test
    void anAdministratorAccountCannotBeTakenOverByASystemAdministratorWhoIsNotAnAdministrator() {
        String id = keycloak.seedUser("some.admin", "sa@example.test", true, "g-prism", "ADMIN");
        Page page = usersPage("e2e-sysonly");

        openSetPassword(page, "some.admin");
        typePasswords(page, GOOD, GOOD);
        page.locator("#user-pw-set").click();

        page.getByText("Only an administrator can change administrator accounts.").first().waitFor();
        assertEquals(null, keycloak.passwordOf(id));
    }

    @Test
    void aSystemAdministratorInBmsCannotSetAPasswordForAPrismPerson() {
        String prism = keycloak.seedUser("prism.target", "pt@example.test", true, "g-prism", "USER");
        String bms = keycloak.seedUser("bms.target", "bt@example.test", true, "g-bms", "USER");
        Page page = usersPage("e2e-sys-bms");

        openSetPassword(page, "prism.target");
        typePasswords(page, GOOD, GOOD);
        page.locator("#user-pw-set").click();
        page.getByText("Your account can only set passwords for people in").first().waitFor();
        assertEquals(null, keycloak.passwordOf(prism), "no credential change across organizations");

        page.navigate(url("/manage/users"));
        page.locator("#user-new").waitFor();
        openSetPassword(page, "bms.target");
        typePasswords(page, GOOD, GOOD);
        page.locator("#user-pw-set").click();
        page.getByText("Temporary password set for bms.target").first().waitFor();
        assertEquals(GOOD, keycloak.passwordOf(bms));
    }

    @Test
    void thePasswordFieldsAtCreationAreForSystemAdministratorsAndCreateAnAccountWithATemporaryPasswordAndNoEmail() {
        Page admin = usersPage("e2e-admin");
        admin.locator("#user-new").click();
        admin.locator("#user-org").waitFor();
        assertFalse(admin.locator("#user-temp-password").isVisible(), "not offered to an administrator who is not a system administrator");
        admin.keyboard().press("Escape");

        Page page = usersPage("e2e-sysonly");
        page.locator("#user-new").click();
        page.locator("#user-temp-password").waitFor();

        fillPerson(page, "made.with.password");
        chooseOrganization(page, "PRISM");
        chooseRole(page, "USER");

        // a mismatch stops it before the account exists
        page.locator("#user-temp-password input").fill(GOOD);
        page.locator("#user-temp-password-confirm input").fill("different-1");
        page.locator("#user-create").click();
        page.getByText("The two passwords do not match.").first().waitFor();
        assertEquals(0, keycloak.count("made.with.password"));

        page.locator("#user-temp-password-confirm input").fill(GOOD);
        page.locator("#user-create").click();
        waitForResult(page);

        assertEquals("DONE", status(page, "ACCOUNT"));
        assertEquals("DONE", status(page, "PASSWORD"));
        assertEquals("SKIPPED", status(page, "EMAIL"));
        var created = keycloak.find("made.with.password").orElseThrow();
        assertEquals(GOOD, keycloak.passwordOf(created.id()));
        assertEquals(Boolean.TRUE, keycloak.passwordWasTemporary(created.id()));
        assertEquals(0, keycloak.emailsSent(), "no SMTP involved");
        assertFalse(page.locator("#user-setup-result").innerText().contains(GOOD), "the result never shows the password");
        assertEquals(0, jdbc.queryForObject("select count(*) from audit_event where message like ?", Integer.class, "%Temp-Pass%"));
    }

    @Test
    void aPasswordKeycloakRefusesAtCreationLeavesTheAccountAndSaysWhatToDo() {
        Page page = usersPage("e2e-sysonly");
        page.locator("#user-new").click();
        page.locator("#user-temp-password").waitFor();

        fillPerson(page, "policy.refused");
        chooseOrganization(page, "BMS");
        chooseRole(page, "USER");
        page.locator("#user-temp-password input").fill("NoDigitsHere");
        page.locator("#user-temp-password-confirm input").fill("NoDigitsHere");
        page.locator("#user-create").click();
        waitForResult(page);

        assertEquals("DONE", status(page, "ACCOUNT"));
        assertEquals("DONE", status(page, "ORGANIZATION"));
        assertEquals("FAILED", status(page, "PASSWORD"));
        assertTrue(stepText(page, "PASSWORD").contains("numerical digits"));
        assertTrue(stepText(page, "PASSWORD").contains("Set Temporary Password"));
        assertEquals(1, keycloak.count("policy.refused"));
        assertEquals(null, keycloak.passwordOf(keycloak.find("policy.refused").orElseThrow().id()));
        assertFalse(page.locator("vaadin-dialog-overlay[opened]").innerText().contains("NoDigitsHere"), "the password is not on screen");
    }

    // ------------------------------------------------------------------ PRISM and BMS

    @Test
    void anAdministratorInBmsCanOfferOnlyBmsAndNeverTheSystemAdministratorRole() {
        Page page = usersPage("e2e-boss-bms");
        page.locator("#user-new").click();

        List<String> offered = offeredOrganizations(page);
        assertEquals(List.of("BMS"), offered, "a BMS administrator cannot place anyone in PRISM");

        page.locator("#user-role").click();
        List<String> roles = page.locator("vaadin-select-item").allInnerTexts().stream().map(String::trim).toList();
        assertTrue(roles.contains("USER"));
        assertFalse(roles.contains("SYSTEM_ADMIN"), "only a system administrator grants that: " + roles);
    }

    @Test
    void anAdministratorInBmsCannotMoveAPrismPersonEvenByCraftingTheRequest() {
        keycloak.seedUser("prism.person", "pp@example.test", true, "g-prism", "USER");
        Page page = usersPage("e2e-boss-bms");

        detailOf(page, "prism.person");
        page.locator("#user-org-select vaadin-radio-button").filter(new Locator.FilterOptions().setHasText("BMS")).click();
        page.locator("#user-org-change").click();
        page.locator("vaadin-confirm-dialog-overlay[opened] [slot=confirm-button]").click();

        page.getByText("Your account can only manage people in").first().waitFor();
        assertEquals(Set.of("/PRISM"), keycloak.groupPathsOf(keycloak.find("prism.person").orElseThrow().id()));
    }

    @Test
    void aSystemAdministratorMayPlaceInEitherOrganization() {
        Page page = usersPage("e2e-sysonly");
        page.locator("#user-new").click();

        List<String> offered = offeredOrganizations(page);
        assertEquals(List.of("PRISM", "BMS"), offered);
    }
}
