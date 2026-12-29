package com.bms.processing.keycloak;

import com.bms.processing.keycloak.AccountSetupResult.Status;
import com.bms.processing.keycloak.AccountSetupResult.StepName;
import com.bms.processing.keycloak.KeycloakAdminException.Kind;
import com.bms.processing.keycloak.KeycloakModels.KeycloakGroup;
import com.bms.processing.keycloak.KeycloakModels.KeycloakRole;
import com.bms.processing.keycloak.KeycloakModels.KeycloakUser;
import com.bms.processing.keycloak.KeycloakModels.NewUser;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.junit.jupiter.SpringJUnitConfig;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringJUnitConfig(KeycloakUserServiceTest.Config.class)
@WithMockUser(username = "boss", roles = "ADMIN")
class KeycloakUserServiceTest {

    static final FakeKeycloak fake = new FakeKeycloak();
    static final AuditEventService audit = mock(AuditEventService.class);
    static final CurrentUserService currentUser = mock(CurrentUserService.class);
    static final OnboardingPolicy policy = mock(OnboardingPolicy.class);

    @Configuration
    @EnableMethodSecurity
    static class Config {
        @Bean("access")
        com.bms.processing.config.AccessPolicy access() {
            return new com.bms.processing.config.AccessPolicy(true);
        }

        @Bean
        KeycloakUserService keycloakUserService() {
            return new KeycloakUserService(fake, audit, currentUser, policy, "ADMIN,USER,VIEWER,SYSTEM_ADMIN");
        }
    }

    @Autowired KeycloakUserService service;

    private String bossId;
    private String otherAdminId;
    private String userId;

    @BeforeEach
    void setUp() {
        fake.reset();
        reset(audit, currentUser, policy);

        bossId = fake.addUser("boss", "boss@example.test", true, "ADMIN");
        otherAdminId = fake.addUser("second-admin", "admin2@example.test", true, "ADMIN");
        userId = fake.addUser("worker", "worker@example.test", true, "USER");

        when(currentUser.getUsername()).thenReturn("boss");
        when(currentUser.getUserId()).thenReturn(Optional.of(bossId));
        when(currentUser.isAdmin()).thenReturn(true);
        when(currentUser.isPrism()).thenReturn(true); // the acting administrator belongs to PRISM unless a test says otherwise

        // the default onboarding policy: nothing email-dependent on the account, the usual actions in the emailed link
        when(policy.accountActions()).thenReturn(Set.of());
        when(policy.emailActions()).thenReturn(List.of("UPDATE_PASSWORD", "VERIFY_EMAIL"));
        when(policy.devMarkEmailVerified()).thenReturn(false);
    }

    private static NewUser person(String username) {
        return new NewUser(username, username + "@example.test", "First", "Last");
    }

    private AccountSetupResult create(String username, Organization org, String role, boolean email) {
        return service.createUser(person(username), org, Set.of(role), email);
    }

    // ------------------------------------------------------------ system administrators managing accounts (Phase 2.1)

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorAloneMayManageOrdinaryAccounts() {
        when(currentUser.isAdmin()).thenReturn(false);
        when(currentUser.isPrism()).thenReturn(false);
        when(currentUser.isSystemAdmin()).thenReturn(true);

        assertEquals(3, service.search("", 0, 10).size());

        AccountSetupResult created = service.createUser(
                new NewUser("newbie", "newbie@example.test", "", ""), Organization.BMS, Set.of("USER"), false);

        assertTrue(created.complete());
        assertTrue(fake.roleNames(created.userId()).contains("USER"));

        service.grantRole(userId, "VIEWER");
        service.revokeRole(userId, "USER");
        service.setEnabled(userId, false);

        assertTrue(fake.roleNames(userId).contains("VIEWER"));
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorAloneCannotCreateGrantRevokeOrDisableAdministrators() {
        when(currentUser.isAdmin()).thenReturn(false);
        when(currentUser.isSystemAdmin()).thenReturn(true);

        var create = assertThrows(KeycloakAdminException.class,
                () -> service.createUser(new NewUser("sneaky", "sneaky@example.test", "", ""), Organization.PRISM, Set.of("ADMIN"), false));
        assertTrue(create.getMessage().contains("Only an administrator"));
        assertThrows(KeycloakAdminException.class, () -> service.grantRole(userId, "ADMIN"));
        assertThrows(KeycloakAdminException.class, () -> service.revokeRole(otherAdminId, "ADMIN"));
        assertThrows(KeycloakAdminException.class, () -> service.setEnabled(otherAdminId, false));

        assertEquals(3, fake.users.size(), "no account was created");
        assertFalse(fake.roleNames(userId).contains("ADMIN"), "a system administrator cannot make anyone an administrator");
        assertTrue(fake.roleNames(otherAdminId).contains("ADMIN"));
        assertTrue(fake.users.get(otherAdminId).enabled());
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorMayGrantTheSystemAdministratorRole() {
        when(currentUser.isAdmin()).thenReturn(false);
        when(currentUser.isSystemAdmin()).thenReturn(true);

        service.grantRole(userId, "SYSTEM_ADMIN");

        assertTrue(fake.roleNames(userId).contains("SYSTEM_ADMIN"));
    }

    @Test
    @WithMockUser(username = "both", roles = {"ADMIN", "SYSTEM_ADMIN"})
    void anAccountThatIsBothAnAdministratorAndASystemAdministratorCombinesTheRights() {
        when(currentUser.isAdmin()).thenReturn(true);
        when(currentUser.isSystemAdmin()).thenReturn(true);

        service.grantRole(userId, "ADMIN");
        service.grantRole(userId, "SYSTEM_ADMIN");

        assertTrue(fake.roleNames(userId).containsAll(Set.of("ADMIN", "SYSTEM_ADMIN")));
    }

    // ------------------------------------------------------------ authorization

    @Test
    @WithMockUser(username = "worker", roles = "USER")
    void nonAdministratorsCannotUseAnyOperation() {
        assertThrows(AccessDeniedException.class, () -> service.search("", 0, 10));
        assertThrows(AccessDeniedException.class, () -> service.getDetails(userId));
        assertThrows(AccessDeniedException.class, () -> service.listGroups());
        assertThrows(AccessDeniedException.class, () -> service.assignableOrganizations());
        assertThrows(AccessDeniedException.class, () -> service.assignableRoles());
        assertThrows(AccessDeniedException.class, () -> service.canSetTemporaryPasswords());
        assertThrows(AccessDeniedException.class, () -> service.setTemporaryPassword(userId, "Temp-Pass-4821"));
        assertThrows(AccessDeniedException.class,
                () -> service.createUser(person("n1"), Organization.PRISM, Set.of("USER"), false));
        assertThrows(AccessDeniedException.class, () -> service.completeSetup(userId, Organization.PRISM, Set.of("USER"), false));
        assertThrows(AccessDeniedException.class, () -> service.changeOrganization(userId, Set.of(), Organization.BMS));
        assertThrows(AccessDeniedException.class, () -> service.setEnabled(userId, false));
        assertThrows(AccessDeniedException.class, () -> service.grantRole(userId, "ADMIN"));
        assertThrows(AccessDeniedException.class, () -> service.revokeRole(userId, "USER"));
        assertThrows(AccessDeniedException.class, () -> service.addToGroup(userId, "g"));
        assertThrows(AccessDeniedException.class, () -> service.removeFromGroup(userId, "g"));
        assertThrows(AccessDeniedException.class, () -> service.sendPasswordReset(userId));

        assertEquals(3, fake.users.size(), "nothing may have changed");
        assertTrue(fake.operations.isEmpty());
    }

    @Test
    @WithMockUser(username = "anyone", roles = "VIEWER")
    void viewersAreRejectedToo() {
        assertThrows(AccessDeniedException.class, () -> service.search("", 0, 10));
    }

    // ------------------------------------------------------------ last administrator protection

    @Test
    void theLastEnabledAdministratorCannotBeDisabledOrDemoted() {
        // boss is acting, so make boss the only admin and try to remove the other one: allowed
        service.revokeRole(otherAdminId, "ADMIN");

        // now try to take the last one away from a different caller identity
        when(currentUser.getUserId()).thenReturn(Optional.of(userId));

        var disable = assertThrows(KeycloakAdminException.class, () -> service.setEnabled(bossId, false));
        assertTrue(disable.getMessage().contains("last enabled administrator"));

        var demote = assertThrows(KeycloakAdminException.class, () -> service.revokeRole(bossId, "ADMIN"));
        assertTrue(demote.getMessage().contains("last enabled administrator"));

        assertTrue(fake.users.get(bossId).enabled());
        assertTrue(fake.roleNames(bossId).contains("ADMIN"));
    }

    @Test
    void aDisabledAdministratorDoesNotCountAsUsable() {
        service.setEnabled(otherAdminId, false);

        when(currentUser.getUserId()).thenReturn(Optional.of(userId));

        assertThrows(KeycloakAdminException.class, () -> service.revokeRole(bossId, "ADMIN"));
        assertThrows(KeycloakAdminException.class, () -> service.setEnabled(bossId, false));
    }

    @Test
    void administratorsCannotDisableOrDemoteThemselvesEvenWhenOthersExist() {
        var disable = assertThrows(KeycloakAdminException.class, () -> service.setEnabled(bossId, false));
        assertTrue(disable.getMessage().contains("your own account"));

        var demote = assertThrows(KeycloakAdminException.class, () -> service.revokeRole(bossId, "ADMIN"));
        assertTrue(demote.getMessage().contains("your own account"));

        assertTrue(fake.users.get(bossId).enabled());
    }

    @Test
    void anotherAdministratorMayBeDemotedWhenAUsableOneRemains() {
        service.revokeRole(otherAdminId, "ADMIN");

        assertFalse(fake.roleNames(otherAdminId).contains("ADMIN"));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_ROLE_REVOKED"), any(), any(), any(), eq("boss"), eq(false));
    }

    // ------------------------------------------------------------ role and group rules

    @Test
    void onlyConfiguredApplicationRolesCanBeAssigned() {
        fake.realmRoles.put("realm-admin", "r-x");
        fake.realmRoles.put("offline_access", "r-y");

        assertThrows(KeycloakAdminException.class, () -> service.grantRole(userId, "realm-admin"));
        assertThrows(KeycloakAdminException.class, () -> service.grantRole(userId, "offline_access"));
        assertThrows(KeycloakAdminException.class, () -> service.grantRole(userId, ""));
        assertThrows(KeycloakAdminException.class, () -> service.grantRole(userId, null));
        assertThrows(KeycloakAdminException.class, () -> service.revokeRole(userId, "realm-admin"));
        assertThrows(KeycloakAdminException.class,
                () -> service.createUser(person("someone"), Organization.PRISM, Set.of("realm-admin"), false));

        assertEquals(Set.of("USER"), fake.roleNames(userId));
        assertFalse(fake.users.values().stream().anyMatch(u -> u.username().equals("someone")),
                "no account may be created when its role request is rejected");
    }

    @Test
    void grantingAndRevokingRolesIsIdempotentAndAudited() {
        service.grantRole(userId, "viewer");
        service.grantRole(userId, "VIEWER");
        service.revokeRole(userId, "viewer");
        service.revokeRole(userId, "viewer");

        assertEquals(Set.of("USER"), fake.roleNames(userId));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_ROLE_GRANTED"), any(), any(), any(), eq("boss"), eq(false));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_ROLE_REVOKED"), any(), any(), any(), eq("boss"), eq(false));
    }

    @Test
    void groupMembershipOnlyAcceptsGroupsThatExist() {
        fake.groups.put("g-lab", new KeycloakGroup("g-lab", "Lab", "/Lab", null));

        service.addToGroup(userId, "g-lab");
        assertEquals(Set.of("g-lab"), fake.memberships.get(userId));

        var unknown = assertThrows(KeycloakAdminException.class, () -> service.addToGroup(userId, "made-up"));
        assertEquals(Kind.NOT_FOUND, unknown.getKind());

        service.removeFromGroup(userId, "g-lab");
        assertTrue(fake.memberships.getOrDefault(userId, Set.of()).isEmpty());
    }

    @Test
    void theGenericGroupControlsCannotTouchOrganizationMembership() {
        // one door for organizations: the generic controls could otherwise put an account in both, or in neither
        var add = assertThrows(KeycloakAdminException.class, () -> service.addToGroup(userId, "g-prism"));
        var remove = assertThrows(KeycloakAdminException.class, () -> service.removeFromGroup(userId, "g-bms"));

        assertEquals(Kind.INVALID, add.getKind());
        assertEquals(Kind.INVALID, remove.getKind());
        assertTrue(fake.memberships.getOrDefault(userId, Set.of()).isEmpty());
    }

    @Test
    void detailsExposeOnlyApplicationRolesNotKeycloakInternalOnes() {
        fake.realmRoles.put("default-roles-prism", "r-d");
        fake.grant(userId, "default-roles-prism");

        var details = service.getDetails(userId);

        assertEquals(Set.of("USER"), details.roles());
    }

    @Test
    void detailsReportTheOrganizationsOfAnAccount() {
        fake.memberships.put(userId, new LinkedHashSet<>(List.of("g-bms")));

        assertEquals(EnumSet.of(Organization.BMS), service.getDetails(userId).organizations());
        assertEquals(EnumSet.noneOf(Organization.class), service.getDetails(otherAdminId).organizations());

        fake.memberships.put(otherAdminId, new LinkedHashSet<>(List.of("g-bms", "g-prism")));
        assertEquals(EnumSet.of(Organization.PRISM, Organization.BMS), service.getDetails(otherAdminId).organizations());
    }

    // ------------------------------------------------------------ creation: input, organization, role

    @Test
    void creatingAnAccountValidatesInputAndNeverHandlesAPassword() {
        for (var bad : List.of(
                new NewUser("ab", "a@example.test", "", ""),
                new NewUser("has space", "a@example.test", "", ""),
                new NewUser("valid.name", "not-an-email", "", ""),
                new NewUser("valid.name", "a@example.test", "x".repeat(101), ""),
                new NewUser(null, "a@example.test", "", ""))) {
            assertThrows(KeycloakAdminException.class, () -> service.createUser(bad, Organization.PRISM, Set.of("USER"), false));
        }
        assertEquals(3, fake.users.size());

        AccountSetupResult result = service.createUser(
                new NewUser(" new.user ", " new@example.test ", "New", "User"), Organization.PRISM, Set.of("user"), true);

        assertTrue(result.complete());
        assertEquals("new.user", fake.users.get(result.userId()).username());
        assertEquals(Set.of("USER"), fake.roleNames(result.userId()));
        assertEquals(List.of("UPDATE_PASSWORD", "VERIFY_EMAIL"), fake.lastActions);
    }

    @Test
    void anOrganizationAndARoleAreRequiredSoNoUnassignedHumanAccountCanBeCreated() {
        var noOrg = assertThrows(KeycloakAdminException.class, () -> service.createUser(person("nobody"), null, Set.of("USER"), false));
        var noRole = assertThrows(KeycloakAdminException.class,
                () -> service.createUser(person("nobody"), Organization.PRISM, Set.of(), false));
        var nullRole = assertThrows(KeycloakAdminException.class,
                () -> service.createUser(person("nobody"), Organization.PRISM, null, false));

        assertEquals(Kind.INVALID, noOrg.getKind());
        assertTrue(noOrg.getMessage().contains("organization"));
        assertEquals(Kind.INVALID, noRole.getKind());
        assertEquals(Kind.INVALID, nullRole.getKind());
        assertEquals(3, fake.users.size(), "nothing was created");
        assertTrue(fake.operations.isEmpty());
    }

    @Test
    void serviceAccountsAreNotCreatedThroughTheOrdinaryWorkflow() {
        var ex = assertThrows(KeycloakAdminException.class,
                () -> service.createUser(person("service-account-prism"), Organization.PRISM, Set.of("USER"), false));

        assertEquals(Kind.INVALID, ex.getKind());
        assertEquals(3, fake.users.size());
    }

    @Test
    void theNewAccountIsPlacedInTheChosenOrganizationGroupAndOnlyThatOne() {
        AccountSetupResult prism = create("pat.prism", Organization.PRISM, "USER", false);
        AccountSetupResult bms = create("bea.bms", Organization.BMS, "VIEWER", false);

        assertTrue(prism.complete());
        assertTrue(bms.complete());
        assertEquals(Set.of("g-prism"), fake.memberships.get(prism.userId()));
        assertEquals(Set.of("g-bms"), fake.memberships.get(bms.userId()));
        assertEquals(Set.of("VIEWER"), fake.roleNames(bms.userId()));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_ORGANIZATION_ASSIGNED"), any(), any(), eq("BMS"), eq("boss"), eq(false));
    }

    @Test
    void everyApplicationRoleIsStillSupportedAtCreationWithItsRestrictions() {
        when(currentUser.isSystemAdmin()).thenReturn(true);

        for (String role : List.of("ADMIN", "USER", "VIEWER", "SYSTEM_ADMIN")) {
            AccountSetupResult result = create("acct." + role.toLowerCase(), Organization.PRISM, role, false);

            assertTrue(result.complete(), role);
            assertEquals(Set.of(role), fake.roleNames(result.userId()));
        }

        when(currentUser.isSystemAdmin()).thenReturn(false);
        var denied = assertThrows(KeycloakAdminException.class, () -> create("acct.nope", Organization.PRISM, "SYSTEM_ADMIN", false));
        assertTrue(denied.getMessage().contains("system administrator"));
    }

    @Test
    void theRolesAnAdministratorMayOfferFollowTheirOwnRights() {
        when(currentUser.isSystemAdmin()).thenReturn(false);
        assertEquals(List.of("ADMIN", "USER", "VIEWER"), List.copyOf(service.assignableRoles()));

        when(currentUser.isAdmin()).thenReturn(false);
        when(currentUser.isSystemAdmin()).thenReturn(true);
        assertEquals(List.of("USER", "VIEWER", "SYSTEM_ADMIN"), List.copyOf(service.assignableRoles()));
    }

    // ------------------------------------------------------------ creation: required actions and email (the login error)

    @Test
    void anAccountCreatedWithoutTheEmailOptionCarriesNothingEmailDependentAndSendsNothing() {
        AccountSetupResult result = create("manual.pw", Organization.PRISM, "USER", false);

        assertTrue(result.complete());
        assertEquals(0, fake.emailsSent, "unticking the option must not start a dashboard-requested email");
        assertTrue(fake.lastActions.isEmpty());
        assertEquals(Status.SKIPPED, result.status(StepName.EMAIL));
        assertEquals(Status.SKIPPED, result.status(StepName.REQUIRED_ACTIONS));
        assertFalse(fake.requiredActions.containsKey(result.userId()), "no required action is stored on the account");
        assertEquals(Boolean.FALSE, fake.emailVerified.get(result.userId()), "an address is never marked verified by default");
        verify(audit, never()).logEvent(any(), eq("KEYCLOAK_SETUP_EMAIL_SENT"), any(), any(), any(), any(), any());
    }

    @Test
    void tickingTheEmailOptionSendsOneEmailAndStoresNoRequiredActionsOnTheAccount() {
        AccountSetupResult result = create("emailed", Organization.BMS, "USER", true);

        assertEquals(1, fake.emailsSent);
        assertEquals(List.of("UPDATE_PASSWORD", "VERIFY_EMAIL"), fake.lastActions, "the actions travel in the link, not on the account");
        assertFalse(fake.requiredActions.containsKey(result.userId()));
        assertEquals(Status.DONE, result.status(StepName.EMAIL));
    }

    @Test
    void requiredActionsAreAddedOnlyWhenTheOnboardingPolicyIsExplicitlyConfiguredWithThem() {
        when(policy.accountActions()).thenReturn(Set.of("UPDATE_PASSWORD"));

        AccountSetupResult result = create("temp.pw", Organization.PRISM, "USER", false);

        assertEquals(Status.DONE, result.status(StepName.REQUIRED_ACTIONS));
        assertEquals(Set.of("UPDATE_PASSWORD"), fake.requiredActions.get(result.userId()));
        assertFalse(fake.requiredActions.get(result.userId()).contains("VERIFY_EMAIL"));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_REQUIRED_ACTIONS_SET"), any(), any(), any(), eq("boss"), eq(false));
    }

    @Test
    void theDevelopmentPolicyCreatesAccountsWithTheEmailVerifiedAndSaysSoInTheAudit() {
        when(policy.devMarkEmailVerified()).thenReturn(true);

        AccountSetupResult result = create("dev.user", Organization.PRISM, "USER", false);

        assertEquals(Boolean.TRUE, fake.emailVerified.get(result.userId()));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_DEV_EMAIL_MARKED_VERIFIED"), any(), any(), any(), eq("boss"), eq(false));
    }

    @Test
    void thePasswordResetStillSendsOnlyTheUpdatePasswordAction() {
        service.sendPasswordReset(userId);

        assertEquals(List.of("UPDATE_PASSWORD"), fake.lastActions);
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_PASSWORD_RESET_SENT"), any(), any(), any(), eq("boss"), eq(false));

        service.setEnabled(userId, false);
        assertThrows(KeycloakAdminException.class, () -> service.sendPasswordReset(userId));

        String noEmail = fake.addUser("noemail", null, true, "USER");
        assertThrows(KeycloakAdminException.class, () -> service.sendPasswordReset(noEmail));
    }

    // ------------------------------------------------------------ creation: partial success, failures, retry

    @Test
    void accountCreationFailureIsReportedAsSuchAndLeavesNothingBehind() {
        fake.failures.put("createUser", new KeycloakAdminException(Kind.UNREACHABLE, "Keycloak could not be reached. Try again shortly."));

        var ex = assertThrows(KeycloakAdminException.class, () -> create("never.made", Organization.PRISM, "USER", true));

        assertEquals(Kind.UNREACHABLE, ex.getKind());
        assertEquals(3, fake.users.size());
        verify(audit, never()).logEvent(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void aMissingRoleOrOrganizationGroupInKeycloakIsFoundBeforeTheAccountIsCreated() {
        fake.groups.remove("g-bms");
        var noGroup = assertThrows(KeycloakAdminException.class, () -> create("early.one", Organization.BMS, "USER", false));
        assertEquals(Kind.NOT_FOUND, noGroup.getKind());
        assertTrue(noGroup.getMessage().contains("/BMS"));

        fake.realmRoles.remove("VIEWER");
        var noRole = assertThrows(KeycloakAdminException.class, () -> create("early.two", Organization.PRISM, "VIEWER", false));
        assertEquals(Kind.NOT_FOUND, noRole.getKind());

        assertEquals(3, fake.users.size(), "a half-configured realm must not leave half-made accounts");
    }

    @Test
    void aRoleFailureAfterCreationIsPartialSuccessAndHoldsTheEmailBack() {
        fake.failures.put("addUserRealmRoles", new KeycloakAdminException(Kind.FORBIDDEN,
                "Prism's Keycloak service account is not permitted to do that. Check its realm-management roles."));

        AccountSetupResult result = create("half.way", Organization.PRISM, "USER", true);

        assertTrue(result.partial());
        assertEquals(Status.DONE, result.status(StepName.ACCOUNT));
        assertEquals(Status.FAILED, result.status(StepName.ROLE));
        assertTrue(result.step(StepName.ROLE).orElseThrow().message().contains("realm-management"));
        assertEquals(Status.DONE, result.status(StepName.ORGANIZATION), "the steps are independent: the organization still went in");
        assertEquals(Status.HELD, result.status(StepName.EMAIL), "no setup email for an account that cannot sign in usefully yet");
        assertEquals(0, fake.emailsSent);
        assertTrue(fake.users.values().stream().anyMatch(u -> u.username().equals("half.way")));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_SETUP_STEP_FAILED"), any(), any(), any(), eq("boss"), eq(false));
    }

    @Test
    void anOrganizationFailureIsReportedOnItsOwn() {
        fake.failures.put("addUserToGroup", new KeycloakAdminException(Kind.OTHER, "Keycloak returned an error (HTTP 500)."));

        AccountSetupResult result = create("org.fail", Organization.BMS, "USER", false);

        assertEquals(Status.DONE, result.status(StepName.ROLE));
        assertEquals(Status.FAILED, result.status(StepName.ORGANIZATION));
        assertTrue(fake.memberships.getOrDefault(result.userId(), Set.of()).isEmpty());
    }

    @Test
    void aRequiredActionFailureIsReportedOnItsOwn() {
        when(policy.accountActions()).thenReturn(Set.of("UPDATE_PASSWORD"));
        fake.failures.put("setUserRequiredActions", new KeycloakAdminException(Kind.INVALID, "Keycloak rejected the request as invalid."));

        AccountSetupResult result = create("action.fail", Organization.PRISM, "USER", false);

        assertEquals(Status.FAILED, result.status(StepName.REQUIRED_ACTIONS));
        assertEquals(Status.DONE, result.status(StepName.ROLE));
        assertEquals(Status.DONE, result.status(StepName.ORGANIZATION));
    }

    @Test
    void anUnavailableKeycloakMailServerIsACleanEmailFailureNotAnAccountFailure() {
        fake.failures.put("sendActionsEmail", new KeycloakAdminException(Kind.EMAIL_DELIVERY,
                "Keycloak could not send the email. Its mail server is not configured or did not accept the message."));

        AccountSetupResult result = create("no.smtp", Organization.PRISM, "USER", true);

        assertEquals(Status.DONE, result.status(StepName.ACCOUNT));
        assertEquals(Status.DONE, result.status(StepName.ROLE));
        assertEquals(Status.DONE, result.status(StepName.ORGANIZATION));
        assertEquals(Status.FAILED, result.status(StepName.EMAIL));

        String message = result.step(StepName.EMAIL).orElseThrow().message();
        assertTrue(message.contains("mail server"));
        assertTrue(message.contains("The account itself is fine"));
        assertTrue(result.partial());
        verify(audit, never()).logEvent(any(), eq("KEYCLOAK_SETUP_EMAIL_SENT"), any(), any(), any(), any(), any());
    }

    @Test
    void retryingFinishesTheMissingStepsWithoutCreatingASecondAccountOrASecondEmail() {
        fake.failures.put("addUserRealmRoles", new KeycloakAdminException(Kind.FORBIDDEN, "not permitted"));

        AccountSetupResult first = create("retry.me", Organization.PRISM, "USER", true);
        assertTrue(first.partial());
        int accounts = fake.users.size();

        // the administrator fixes the service account's roles and retries from the result dialog
        fake.failures.clear();
        AccountSetupResult second = service.completeSetup(first.userId(), Organization.PRISM, Set.of("USER"), true);

        assertTrue(second.complete(), second.toString());
        assertEquals(accounts, fake.users.size(), "no duplicate account");
        assertEquals(Set.of("USER"), fake.roleNames(first.userId()));
        assertEquals(Set.of("g-prism"), fake.memberships.get(first.userId()));
        assertEquals(1, fake.emailsSent);

        // and doing it again changes nothing further
        AccountSetupResult third = service.completeSetup(first.userId(), Organization.PRISM, Set.of("USER"), false);
        assertTrue(third.complete());
        assertEquals(Status.DONE, third.status(StepName.ROLE));
        assertEquals(1, fake.emailsSent);
        assertEquals(Set.of("g-prism"), fake.memberships.get(first.userId()));
    }

    @Test
    void creatingAnAccountThatAlreadyExistsIsRefusedAsADuplicate() {
        create("only.once", Organization.PRISM, "USER", false);
        int accounts = fake.users.size();

        var again = assertThrows(KeycloakAdminException.class, () -> create("only.once", Organization.PRISM, "USER", false));
        var otherCase = assertThrows(KeycloakAdminException.class, () -> create("Only.Once", Organization.PRISM, "USER", false));
        var existing = assertThrows(KeycloakAdminException.class, () -> create("worker", Organization.PRISM, "USER", false));

        assertEquals(Kind.CONFLICT, again.getKind());
        assertTrue(again.getMessage().contains("finish its setup"));
        assertEquals(Kind.CONFLICT, otherCase.getKind());
        assertEquals(Kind.CONFLICT, existing.getKind());
        assertEquals(accounts, fake.users.size());
    }

    @Test
    void twoSimultaneousRequestsForTheSameAccountCreateItOnce() throws Exception {
        SecurityContext context = SecurityContextHolder.getContext();
        fake.createGate = new CountDownLatch(1);
        fake.createEntered = new CountDownLatch(1);
        ExecutorService pool = Executors.newFixedThreadPool(2);

        try {
            Future<AccountSetupResult> first = pool.submit(() -> {
                SecurityContextHolder.setContext(context);
                return create("double.click", Organization.PRISM, "USER", false);
            });

            assertTrue(fake.createEntered.await(10, TimeUnit.SECONDS), "the first request is inside Keycloak");

            Future<Object> second = pool.submit(() -> {
                SecurityContextHolder.setContext(context);
                try {
                    create("DOUBLE.click", Organization.PRISM, "USER", false);
                    return "created";
                } catch (KeycloakAdminException ex) {
                    return ex.getKind();
                }
            });

            assertEquals(Kind.CONFLICT, second.get(10, TimeUnit.SECONDS), "the second click is refused while the first is running");

            fake.createGate.countDown();
            assertTrue(first.get(10, TimeUnit.SECONDS).complete());
        } finally {
            fake.createGate.countDown();
            pool.shutdownNow();
        }

        assertEquals(1, fake.users.values().stream().filter(u -> u.username().equalsIgnoreCase("double.click")).count());
    }

    // ------------------------------------------------------------ organization: authority between PRISM and BMS

    @Test
    void anAdministratorInBmsCanPlaceOnlyBmsPeopleAndNeverCreateAPrismAccount() {
        when(currentUser.isPrism()).thenReturn(false);
        when(currentUser.isBms()).thenReturn(true);

        assertEquals(EnumSet.of(Organization.BMS), service.assignableOrganizations());

        var denied = assertThrows(KeycloakAdminException.class, () -> create("bms.makes.prism", Organization.PRISM, "ADMIN", false));
        assertEquals(Kind.INVALID, denied.getKind());
        assertEquals(3, fake.users.size(), "a BMS administrator cannot create the PRISM administrator their own account may not be");

        AccountSetupResult own = create("bms.colleague", Organization.BMS, "USER", false);
        assertTrue(own.complete());
        assertEquals(Set.of("g-bms"), fake.memberships.get(own.userId()));
    }

    @Test
    void anAdministratorInBmsCannotMovePeopleInOrOutOfPrism() {
        when(currentUser.isPrism()).thenReturn(false);
        when(currentUser.isBms()).thenReturn(true);

        fake.memberships.put(userId, new LinkedHashSet<>(List.of("g-prism")));
        String bmsPerson = fake.addUser("bms.person", "b@example.test", true, "USER");
        fake.memberships.put(bmsPerson, new LinkedHashSet<>(List.of("g-bms")));

        // taking a PRISM person out of PRISM
        assertThrows(KeycloakAdminException.class, () -> service.changeOrganization(userId, Set.of(Organization.PRISM), Organization.BMS));
        // giving a BMS person PRISM access
        assertThrows(KeycloakAdminException.class, () -> service.changeOrganization(bmsPerson, Set.of(Organization.BMS), Organization.PRISM));
        // finishing setup into PRISM
        assertThrows(KeycloakAdminException.class, () -> service.completeSetup(bmsPerson, Organization.PRISM, Set.of("USER"), false));

        assertEquals(Set.of("g-prism"), fake.memberships.get(userId));
        assertEquals(Set.of("g-bms"), fake.memberships.get(bmsPerson));
    }

    @Test
    void anAdministratorInPrismMayPlaceInEitherOrganization() {
        assertEquals(EnumSet.allOf(Organization.class), service.assignableOrganizations());

        assertTrue(create("for.prism", Organization.PRISM, "USER", false).complete());
        assertTrue(create("for.bms", Organization.BMS, "USER", false).complete());
    }

    @Test
    void anAdministratorInNeitherOrganizationPlacesNoone() {
        when(currentUser.isPrism()).thenReturn(false);
        when(currentUser.isBms()).thenReturn(false);

        assertTrue(service.assignableOrganizations().isEmpty());
        assertThrows(KeycloakAdminException.class, () -> create("orphan.maker", Organization.BMS, "USER", false));
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorWithoutAnOrganizationMayPlaceInEither() {
        when(currentUser.isAdmin()).thenReturn(false);
        when(currentUser.isPrism()).thenReturn(false);
        when(currentUser.isSystemAdmin()).thenReturn(true);

        assertEquals(EnumSet.allOf(Organization.class), service.assignableOrganizations());
    }

    // ------------------------------------------------------------ organization: changing it later

    @Test
    void changingOrganizationRemovesTheOldMembershipFirstAndEndsInExactlyOne() {
        fake.memberships.put(userId, new LinkedHashSet<>(List.of("g-prism")));

        service.changeOrganization(userId, Set.of(Organization.PRISM), Organization.BMS);

        assertEquals(Set.of("g-bms"), fake.memberships.get(userId));
        assertEquals(List.of("removeUserFromGroup:g-prism", "addUserToGroup:g-bms"), fake.operations,
                "the old membership goes first, so the account is never in both");
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_ORGANIZATION_CHANGED"), any(), eq("PRISM"), eq("BMS"), eq("boss"), eq(false));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_ORGANIZATION_REMOVED"), any(), eq("PRISM"), eq(null), eq("boss"), eq(false));
    }

    @Test
    void ifAddingTheNewOrganizationFailsTheAccountHasNoOrganizationNeverBoth() {
        fake.memberships.put(userId, new LinkedHashSet<>(List.of("g-prism")));
        fake.failures.put("addUserToGroup", new KeycloakAdminException(Kind.OTHER, "Keycloak returned an error (HTTP 500)."));

        assertThrows(KeycloakAdminException.class, () -> service.changeOrganization(userId, Set.of(Organization.PRISM), Organization.BMS));

        assertTrue(fake.memberships.getOrDefault(userId, Set.of()).isEmpty(), "no access rather than access to both");
    }

    @Test
    void anOrganizationChangeBasedOnAStaleViewIsRefusedAndChangesNothing() {
        fake.memberships.put(userId, new LinkedHashSet<>(List.of("g-bms")));

        // the administrator saw PRISM; someone else already moved the account
        var ex = assertThrows(KeycloakAdminException.class,
                () -> service.changeOrganization(userId, Set.of(Organization.PRISM), Organization.PRISM));

        assertEquals(Kind.CONFLICT, ex.getKind());
        assertEquals(Set.of("g-bms"), fake.memberships.get(userId));
        assertTrue(fake.operations.isEmpty());
    }

    @Test
    void anAccountThatIsInBothOrganizationsOrNoneCanBeBroughtToExactlyOne() {
        fake.memberships.put(userId, new LinkedHashSet<>(List.of("g-prism", "g-bms")));
        service.changeOrganization(userId, Set.of(Organization.PRISM, Organization.BMS), Organization.BMS);
        assertEquals(Set.of("g-bms"), fake.memberships.get(userId));

        service.changeOrganization(otherAdminId, Set.of(), Organization.PRISM);
        assertEquals(Set.of("g-prism"), fake.memberships.get(otherAdminId));
    }

    @Test
    void changingToTheOrganizationAnAccountAlreadyHasDoesNothing() {
        fake.memberships.put(userId, new LinkedHashSet<>(List.of("g-prism")));

        service.changeOrganization(userId, Set.of(Organization.PRISM), Organization.PRISM);

        assertTrue(fake.operations.isEmpty());
        verify(audit, never()).logEvent(any(), eq("KEYCLOAK_ORGANIZATION_CHANGED"), any(), any(), any(), any(), any());
    }

    @Test
    void anAdministratorCannotChangeTheirOwnOrganization() {
        fake.memberships.put(bossId, new LinkedHashSet<>(List.of("g-prism")));

        var ex = assertThrows(KeycloakAdminException.class,
                () -> service.changeOrganization(bossId, Set.of(Organization.PRISM), Organization.BMS));

        assertTrue(ex.getMessage().contains("your own account"));
        assertEquals(Set.of("g-prism"), fake.memberships.get(bossId));
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void onlyAnAdministratorMayChangeTheOrganizationOfAnAdministratorAccount() {
        when(currentUser.isAdmin()).thenReturn(false);
        when(currentUser.isSystemAdmin()).thenReturn(true);
        fake.memberships.put(otherAdminId, new LinkedHashSet<>(List.of("g-prism")));

        assertThrows(KeycloakAdminException.class,
                () -> service.changeOrganization(otherAdminId, Set.of(Organization.PRISM), Organization.BMS));

        assertEquals(Set.of("g-prism"), fake.memberships.get(otherAdminId));
    }

    @Test
    void onlyASystemAdministratorMayChangeTheOrganizationOfASystemAdministratorAccount() {
        // the acting administrator is an ADMIN in PRISM but not a system administrator
        when(currentUser.isSystemAdmin()).thenReturn(false);
        String sysop = fake.addUser("sysop2", "sysop2@example.test", true, "SYSTEM_ADMIN");
        fake.memberships.put(sysop, new LinkedHashSet<>(List.of("g-prism")));

        var ex = assertThrows(KeycloakAdminException.class,
                () -> service.changeOrganization(sysop, Set.of(Organization.PRISM), Organization.BMS));

        assertTrue(ex.getMessage().contains("system administrator"));
        assertEquals(Set.of("g-prism"), fake.memberships.get(sysop));

        // and a system administrator who is also an administrator may
        when(currentUser.isSystemAdmin()).thenReturn(true);
        service.changeOrganization(sysop, Set.of(Organization.PRISM), Organization.BMS);
        assertEquals(Set.of("g-bms"), fake.memberships.get(sysop));
    }

    @Test
    void organizationChangesAreRejectedWithoutATarget() {
        assertThrows(KeycloakAdminException.class, () -> service.changeOrganization(userId, Set.of(), null));
        assertThrows(KeycloakAdminException.class, () -> service.changeOrganization("", Set.of(), Organization.BMS));
    }

    // ------------------------------------------------------------ SYSTEM_ADMIN (Phase 2)

    @Test
    void anOrdinaryAdministratorCannotGrantOrRevokeSystemAdmin() {
        when(currentUser.isSystemAdmin()).thenReturn(false);

        var grant = assertThrows(KeycloakAdminException.class, () -> service.grantRole(userId, "SYSTEM_ADMIN"));
        assertTrue(grant.getMessage().contains("system administrator"));

        assertThrows(KeycloakAdminException.class,
                () -> service.createUser(person("sneaky"), Organization.PRISM, Set.of("SYSTEM_ADMIN"), false));

        assertFalse(fake.roleNames(userId).contains("SYSTEM_ADMIN"));
    }

    @Test
    void aSystemAdministratorCanGrantItAndItIsAudited() {
        when(currentUser.isSystemAdmin()).thenReturn(true);

        service.grantRole(userId, "SYSTEM_ADMIN");

        assertTrue(fake.roleNames(userId).contains("SYSTEM_ADMIN"));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_ROLE_GRANTED"), any(), any(), eq("SYSTEM_ADMIN"), eq("boss"), eq(false));
    }

    @Test
    void theLastSystemAdministratorAndOneselfAreProtected() {
        when(currentUser.isSystemAdmin()).thenReturn(true);

        fake.grant(bossId, "SYSTEM_ADMIN");
        fake.grant(userId, "SYSTEM_ADMIN");

        // revoking someone else is fine while another remains
        service.revokeRole(userId, "SYSTEM_ADMIN");
        assertFalse(fake.roleNames(userId).contains("SYSTEM_ADMIN"));

        // oneself, never
        var self = assertThrows(KeycloakAdminException.class, () -> service.revokeRole(bossId, "SYSTEM_ADMIN"));
        assertTrue(self.getMessage().contains("your own account"));

        // the last one cannot be removed or disabled by anyone else either
        when(currentUser.getUserId()).thenReturn(Optional.of(otherAdminId));
        var last = assertThrows(KeycloakAdminException.class, () -> service.revokeRole(bossId, "SYSTEM_ADMIN"));
        assertTrue(last.getMessage().contains("last enabled system administrator"));
        var disable = assertThrows(KeycloakAdminException.class, () -> service.setEnabled(bossId, false));
        assertTrue(disable.getMessage().contains("last enabled system administrator")
                || disable.getMessage().contains("last enabled administrator"));
    }

    @Test
    void anOrdinaryAdministratorCannotDisableASystemAdministrator() {
        fake.grant(userId, "SYSTEM_ADMIN");
        when(currentUser.isSystemAdmin()).thenReturn(false);

        assertThrows(KeycloakAdminException.class, () -> service.setEnabled(userId, false));
        assertTrue(fake.users.get(userId).enabled());
    }

    // ------------------------------------------------------------ temporary passwords

    private static final String PW = "Temp-Pass-4821";

    /** Every text the service handed to the audit trail, flattened, so a test can prove a password is not in any of it. */
    private String everythingAudited() {
        ArgumentCaptor<String> text = ArgumentCaptor.forClass(String.class);
        verify(audit, org.mockito.Mockito.atLeast(0)).logEvent(any(), text.capture(), text.capture(), text.capture(), text.capture(), text.capture(), any());

        return String.join("\n", text.getAllValues().stream().map(String::valueOf).toList());
    }

    private void actAsSystemAdministrator() {
        when(currentUser.isAdmin()).thenReturn(false);
        when(currentUser.isSystemAdmin()).thenReturn(true);
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorWhoIsNotASystemAdministratorCannotSetAPassword() {
        assertThrows(AccessDeniedException.class, () -> service.setTemporaryPassword(userId, PW));

        assertEquals(0, fake.passwordCalls);
        assertFalse(service.canSetTemporaryPasswords());
    }

    @Test
    @WithMockUser(username = "worker", roles = "USER")
    void ordinaryUsersAndViewersCannotSetAPasswordEither() {
        assertThrows(AccessDeniedException.class, () -> service.setTemporaryPassword(userId, PW));

        assertEquals(0, fake.passwordCalls);
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorSetsATemporaryPasswordWithoutAnEmailOrAPlaintextTrace() {
        actAsSystemAdministrator();

        assertTrue(service.canSetTemporaryPasswords());
        service.setTemporaryPassword(userId, PW);

        assertEquals(PW, fake.passwords.get(userId), "Keycloak received it");
        assertEquals(Boolean.TRUE, fake.passwordTemporary.get(userId), "as a temporary password: change required at next sign-in");
        assertEquals(0, fake.emailsSent, "setting a password never sends an email");
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_PASSWORD_SET_TEMPORARY"), any(), any(), any(), eq("boss"), eq(false));
        assertFalse(everythingAudited().contains(PW), "the audit trail names the action and the account, never the password");
        assertFalse(everythingAudited().contains("Temp-Pass"));
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aPasswordPrismCanSeeIsUnacceptableIsRefusedBeforeKeycloakAndNeverEchoed() {
        actAsSystemAdministrator();
        String longName = fake.addUser("long.user.name", "lun@example.test", true, "USER");

        // long enough to pass the length rule, so it is the username rule that refuses it
        var same = assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(longName, "Long.User.Name"));
        assertTrue(same.getMessage().contains("username"));

        for (String bad : new String[] {null, "", "   ", "short1", "x".repeat(129), "WORKER"}) {
            var ex = assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(userId, bad));

            assertEquals(Kind.INVALID, ex.getKind());
            assertFalse(bad != null && !bad.isBlank() && ex.getMessage().contains(bad), "the message must not repeat the password: " + ex.getMessage());
        }

        assertEquals(0, fake.passwordCalls);
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void keycloaksPasswordPolicyIsTheFinalWordAndItsRefusalIsReportedWithoutAnAuditOfSuccess() {
        actAsSystemAdministrator();
        fake.failures.put("resetPassword", new KeycloakAdminException(Kind.PASSWORD_POLICY, "Keycloak rejected the password: Invalid password: minimum length 14."));

        var ex = assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(userId, PW));

        assertEquals(Kind.PASSWORD_POLICY, ex.getKind());
        assertTrue(ex.getMessage().contains("minimum length 14"));
        verify(audit, never()).logEvent(any(), eq("KEYCLOAK_PASSWORD_SET_TEMPORARY"), any(), any(), any(), any(), any());
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorWhoIsNotAnAdministratorCannotTakeOverAnAdministratorAccount() {
        actAsSystemAdministrator();

        var ex = assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(otherAdminId, PW));

        assertTrue(ex.getMessage().contains("Only an administrator"));
        assertEquals(0, fake.passwordCalls);

        // someone who is both may
        when(currentUser.isAdmin()).thenReturn(true);
        service.setTemporaryPassword(otherAdminId, PW);
        assertEquals(PW, fake.passwords.get(otherAdminId));
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void nobodyCanSetATemporaryPasswordOnTheirOwnAccount() {
        actAsSystemAdministrator();
        when(currentUser.getUserId()).thenReturn(Optional.of(userId));

        var ex = assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(userId, PW));

        assertTrue(ex.getMessage().contains("your own account"));
        assertEquals(0, fake.passwordCalls);
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void credentialsCannotBeChangedAcrossOrganizationsByAnAccountThatBelongsToOne() {
        actAsSystemAdministrator();
        when(currentUser.isPrism()).thenReturn(false);
        when(currentUser.isBms()).thenReturn(true); // a system administrator who belongs to BMS

        String prismPerson = fake.addUser("prism.person", "pp@example.test", true, "USER");
        fake.memberships.put(prismPerson, new LinkedHashSet<>(List.of("g-prism")));
        String bmsPerson = fake.addUser("bms.person", "bp@example.test", true, "USER");
        fake.memberships.put(bmsPerson, new LinkedHashSet<>(List.of("g-bms")));
        String both = fake.addUser("both.orgs", "bo@example.test", true, "USER");
        fake.memberships.put(both, new LinkedHashSet<>(List.of("g-bms", "g-prism")));

        assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(prismPerson, PW));
        assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(both, PW));
        assertThrows(KeycloakAdminException.class, () -> service.setTemporaryPassword(userId, PW), "a person in no organization needs a wider scope");
        assertEquals(0, fake.passwordCalls, "nothing was sent to Keycloak");

        service.setTemporaryPassword(bmsPerson, PW);
        assertEquals(PW, fake.passwords.get(bmsPerson));
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void prismStaffAndASystemAdministratorInNeitherOrganizationReachEveryone() {
        actAsSystemAdministrator();

        String prismPerson = fake.addUser("prism.person", "pp@example.test", true, "USER");
        fake.memberships.put(prismPerson, new LinkedHashSet<>(List.of("g-prism")));
        String bmsPerson = fake.addUser("bms.person", "bp@example.test", true, "USER");
        fake.memberships.put(bmsPerson, new LinkedHashSet<>(List.of("g-bms")));

        service.setTemporaryPassword(prismPerson, PW);
        service.setTemporaryPassword(bmsPerson, PW);

        when(currentUser.isPrism()).thenReturn(false); // in neither organization
        service.setTemporaryPassword(userId, PW);

        assertEquals(3, fake.passwordCalls);
    }

    // ------------------------------------------------------------ a temporary password at creation

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorCanGiveANewAccountATemporaryPasswordWithoutAnEmail() {
        actAsSystemAdministrator();

        AccountSetupResult result = service.createUser(person("fresh.start"), Organization.PRISM, Set.of("USER"), false, PW);

        assertTrue(result.complete());
        assertEquals(Status.DONE, result.status(StepName.PASSWORD));
        assertEquals(PW, fake.passwords.get(result.userId()));
        assertEquals(Boolean.TRUE, fake.passwordTemporary.get(result.userId()));
        assertEquals(0, fake.emailsSent);
        assertEquals(Status.SKIPPED, result.status(StepName.EMAIL));
        assertFalse(result.toString().contains(PW), "the result carries no password");
        assertFalse(everythingAudited().contains(PW));
        verify(audit).logEvent(eq(null), eq("KEYCLOAK_PASSWORD_SET_TEMPORARY"), any(), any(), any(), eq("boss"), eq(false));
    }

    @Test
    void withoutAPasswordTheStepIsNotNeededAndKeycloakIsNeverAskedForOne() {
        AccountSetupResult result = service.createUser(person("no.password"), Organization.PRISM, Set.of("USER"), false, "");

        assertEquals(Status.SKIPPED, result.status(StepName.PASSWORD));
        assertEquals(0, fake.passwordCalls);
    }

    @Test
    @WithMockUser(username = "boss", roles = "ADMIN")
    void anAdministratorWhoIsNotASystemAdministratorCannotGiveANewAccountAPassword() {
        assertThrows(AccessDeniedException.class,
                () -> service.createUser(person("sneaky.pw"), Organization.PRISM, Set.of("USER"), false, PW));

        assertEquals(3, fake.users.size(), "no account was created");
        assertEquals(0, fake.passwordCalls);
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void anUnacceptablePasswordStopsCreationBeforeTheAccountExists() {
        actAsSystemAdministrator();

        var ex = assertThrows(KeycloakAdminException.class,
                () -> service.createUser(person("weak.pw"), Organization.PRISM, Set.of("USER"), false, "abc"));

        assertEquals(Kind.INVALID, ex.getKind());
        assertEquals(3, fake.users.size());
        assertEquals(0, fake.passwordCalls);
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void aSystemAdministratorInBmsCannotCreateAPrismAccountWithAPassword() {
        actAsSystemAdministrator();
        when(currentUser.isPrism()).thenReturn(false);
        when(currentUser.isBms()).thenReturn(true);

        assertThrows(KeycloakAdminException.class,
                () -> service.createUser(person("cross.org"), Organization.PRISM, Set.of("USER"), false, PW));

        assertEquals(3, fake.users.size());
        assertEquals(0, fake.passwordCalls);
        assertTrue(service.createUser(person("same.org"), Organization.BMS, Set.of("USER"), false, PW).complete());
    }

    @Test
    @WithMockUser(username = "sysop", roles = "SYSTEM_ADMIN")
    void keycloaksRefusalOfTheCreationPasswordLeavesTheAccountAndDoesNotKeepThePassword() {
        actAsSystemAdministrator();
        fake.failures.put("resetPassword", new KeycloakAdminException(Kind.PASSWORD_POLICY, "Keycloak rejected the password: Invalid password: minimum length 14."));

        AccountSetupResult result = service.createUser(person("policy.fail"), Organization.PRISM, Set.of("USER"), true, PW);

        assertEquals(Status.DONE, result.status(StepName.ACCOUNT));
        assertEquals(Status.DONE, result.status(StepName.ROLE));
        assertEquals(Status.DONE, result.status(StepName.ORGANIZATION));
        assertEquals(Status.FAILED, result.status(StepName.PASSWORD));
        assertTrue(result.step(StepName.PASSWORD).orElseThrow().message().contains("minimum length 14"));
        assertTrue(result.step(StepName.PASSWORD).orElseThrow().message().contains("Set Temporary Password"));
        assertEquals(Status.HELD, result.status(StepName.EMAIL));
        assertEquals(0, fake.emailsSent);

        // retrying the rest never has the password to send again
        fake.failures.clear();
        AccountSetupResult retry = service.completeSetup(result.userId(), Organization.PRISM, Set.of("USER"), false);

        assertTrue(retry.complete());
        assertEquals(Status.SKIPPED, retry.status(StepName.PASSWORD));
        assertEquals(0, fake.passwordCalls);
    }

    // ------------------------------------------------------------ audit and failures

    @Test
    void auditEntriesDescribeTheChangeWithoutSecrets() {
        create("audited", Organization.PRISM, "USER", true);
        service.setEnabled(userId, false);
        service.sendPasswordReset(otherAdminId);

        ArgumentCaptor<String> message = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> type = ArgumentCaptor.forClass(String.class);
        verify(audit, org.mockito.Mockito.atLeastOnce())
                .logEvent(eq(null), type.capture(), message.capture(), any(), any(), eq("boss"), eq(false));

        String all = String.join("\n", message.getAllValues()).toLowerCase();
        assertFalse(all.contains("password="));
        assertFalse(all.contains("token"));
        assertFalse(all.contains("secret"));
        assertTrue(type.getAllValues().containsAll(List.of(
                "KEYCLOAK_USER_CREATED", "KEYCLOAK_ROLES_GRANTED", "KEYCLOAK_ORGANIZATION_ASSIGNED", "KEYCLOAK_SETUP_EMAIL_SENT",
                "KEYCLOAK_USER_DISABLED", "KEYCLOAK_PASSWORD_RESET_SENT")));
    }

    @Test
    void keycloakFailuresPropagateWithoutPretendingSuccessOrAuditing() {
        fake.failNext = new KeycloakAdminException(Kind.UNREACHABLE, "Keycloak could not be reached. Try again shortly.");

        var ex = assertThrows(KeycloakAdminException.class, () -> service.setEnabled(userId, false));
        assertEquals(Kind.UNREACHABLE, ex.getKind());

        assertTrue(fake.users.get(userId).enabled(), "state is unchanged when Keycloak failed");
        verify(audit, never()).logEvent(any(), any(), any(), any(), any(), any(), any());
    }

    // ------------------------------------------------------------ in-memory Keycloak

    static class FakeKeycloak implements KeycloakAdminClient {
        final Map<String, KeycloakUser> users = new LinkedHashMap<>();
        final Map<String, String> realmRoles = new LinkedHashMap<>();
        final Map<String, Set<String>> userRoles = new HashMap<>();
        final Map<String, KeycloakGroup> groups = new LinkedHashMap<>();
        final Map<String, Set<String>> memberships = new HashMap<>();
        final Map<String, Set<String>> requiredActions = new HashMap<>();
        final Map<String, Boolean> emailVerified = new HashMap<>();
        /** Group changes in the order they happened, as "operation:groupId". */
        final List<String> operations = new ArrayList<>();
        /** Operation name to the failure it throws every time (cleared by reset). */
        final Map<String, KeycloakAdminException> failures = new HashMap<>();
        List<String> lastActions = List.of();
        int emailsSent;
        /** Every password Keycloak was asked to set: user id to the value, so a test can prove where it went (and where it did not). */
        final Map<String, String> passwords = new HashMap<>();
        final Map<String, Boolean> passwordTemporary = new HashMap<>();
        int passwordCalls;
        KeycloakAdminException failNext;
        volatile CountDownLatch createGate;
        volatile CountDownLatch createEntered;

        void reset() {
            users.clear();
            realmRoles.clear();
            userRoles.clear();
            groups.clear();
            memberships.clear();
            requiredActions.clear();
            emailVerified.clear();
            operations.clear();
            failures.clear();
            lastActions = List.of();
            emailsSent = 0;
            passwords.clear();
            passwordTemporary.clear();
            passwordCalls = 0;
            failNext = null;
            createGate = null;
            createEntered = null;
            for (String role : List.of("ADMIN", "USER", "VIEWER", "SYSTEM_ADMIN")) {
                realmRoles.put(role, "role-" + role);
            }
            groups.put("g-prism", new KeycloakGroup("g-prism", "PRISM", "/PRISM", null));
            groups.put("g-bms", new KeycloakGroup("g-bms", "BMS", "/BMS", null));
        }

        String addUser(String username, String email, boolean enabled, String... roles) {
            String id = UUID.randomUUID().toString();
            users.put(id, new KeycloakUser(id, username, email, "", "", enabled, true, 0L));
            userRoles.put(id, new LinkedHashSet<>(List.of(roles)));
            return id;
        }

        void grant(String userId, String role) {
            userRoles.computeIfAbsent(userId, k -> new LinkedHashSet<>()).add(role);
        }

        Set<String> roleNames(String userId) {
            return userRoles.getOrDefault(userId, Set.of()).stream()
                    .filter(r -> List.of("ADMIN", "USER", "VIEWER", "SYSTEM_ADMIN").contains(r))
                    .collect(Collectors.toCollection(LinkedHashSet::new));
        }

        private void maybeFail() {
            if (failNext != null) {
                var ex = failNext;
                failNext = null;
                throw ex;
            }
        }

        private void failIf(String operation) {
            KeycloakAdminException ex = failures.get(operation);

            if (ex != null) {
                throw ex;
            }
        }

        @Override public boolean isConfigured() { return true; }

        @Override public List<KeycloakUser> searchUsers(String search, int first, int max) {
            return new ArrayList<>(users.values());
        }

        @Override public KeycloakUser getUser(String userId) {
            maybeFail();
            KeycloakUser user = users.get(userId);
            if (user == null) throw new KeycloakAdminException(Kind.NOT_FOUND, "Keycloak could not find that item.");
            return user;
        }

        @Override public Optional<KeycloakUser> findUserByUsername(String username) {
            return users.values().stream().filter(u -> u.username().equalsIgnoreCase(username)).findFirst();
        }

        @Override public String createUser(NewUser user, boolean verified) {
            failIf("createUser");

            CountDownLatch entered = createEntered;
            CountDownLatch gate = createGate;

            if (entered != null) {
                entered.countDown();
            }

            if (gate != null) {
                try {
                    gate.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }

            String id;
            synchronized (this) {
                id = addUser(user.username(), user.email(), true);
            }
            emailVerified.put(id, verified);
            return id;
        }

        @Override public void setUserRequiredActions(String userId, Set<String> actions) {
            failIf("setUserRequiredActions");
            requiredActions.put(userId, actions);
        }


        @Override public void resetPassword(String userId, String password, boolean temporary) {
            failIf("resetPassword");
            passwordCalls++;
            passwords.put(userId, password);
            passwordTemporary.put(userId, temporary);
        }

        @Override public void setUserEnabled(String userId, boolean enabled) {
            KeycloakUser u = users.get(userId);
            users.put(userId, new KeycloakUser(u.id(), u.username(), u.email(), u.firstName(), u.lastName(), enabled, u.emailVerified(), u.createdTimestamp()));
        }

        @Override public List<KeycloakRole> listRealmRoles() {
            return realmRoles.entrySet().stream().map(e -> new KeycloakRole(e.getValue(), e.getKey())).toList();
        }

        @Override public List<KeycloakRole> getUserRealmRoles(String userId) {
            return userRoles.getOrDefault(userId, Set.of()).stream()
                    .map(r -> new KeycloakRole(realmRoles.getOrDefault(r, "x"), r)).toList();
        }

        @Override public void addUserRealmRoles(String userId, List<KeycloakRole> roles) {
            failIf("addUserRealmRoles");
            roles.forEach(r -> grant(userId, r.name()));
        }

        @Override public void removeUserRealmRoles(String userId, List<KeycloakRole> roles) {
            roles.forEach(r -> userRoles.getOrDefault(userId, new LinkedHashSet<>()).remove(r.name()));
        }

        @Override public List<KeycloakUser> listUsersWithRealmRole(String roleName) {
            return users.values().stream()
                    .filter(u -> userRoles.getOrDefault(u.id(), Set.of()).contains(roleName)).toList();
        }

        @Override public List<KeycloakGroup> listGroups() { return new ArrayList<>(groups.values()); }

        @Override public List<KeycloakGroup> getUserGroups(String userId) {
            return memberships.getOrDefault(userId, Set.of()).stream().map(groups::get).toList();
        }

        @Override public void addUserToGroup(String userId, String groupId) {
            failIf("addUserToGroup");
            operations.add("addUserToGroup:" + groupId);
            memberships.computeIfAbsent(userId, k -> new LinkedHashSet<>()).add(groupId);
        }

        @Override public void removeUserFromGroup(String userId, String groupId) {
            failIf("removeUserFromGroup");
            operations.add("removeUserFromGroup:" + groupId);
            memberships.getOrDefault(userId, new LinkedHashSet<>()).remove(groupId);
        }

        @Override public void sendActionsEmail(String userId, List<String> actions, int lifespanSeconds) {
            failIf("sendActionsEmail");
            lastActions = actions;
            emailsSent++;
        }
    }
}
