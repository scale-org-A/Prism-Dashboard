package com.bms.processing.keycloak;

import com.bms.processing.keycloak.KeycloakAdminException.Kind;
import com.bms.processing.keycloak.KeycloakModels.KeycloakGroup;
import com.bms.processing.keycloak.KeycloakModels.KeycloakRole;
import com.bms.processing.keycloak.KeycloakModels.KeycloakUser;
import com.bms.processing.keycloak.KeycloakModels.NewUser;
import com.bms.processing.keycloak.AccountSetupResult.Status;
import com.bms.processing.keycloak.AccountSetupResult.Step;
import com.bms.processing.keycloak.AccountSetupResult.StepName;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Administrator-facing user management on top of the Keycloak Admin API.
 *
 * Safety rules enforced here (not only in the UI):
 * <ul>
 *   <li>Administrators and system administrators only. Neither implies the other: only an ADMIN may grant, revoke or
 *       disable ADMIN accounts, and only a SYSTEM_ADMIN may do so for SYSTEM_ADMIN accounts, so neither role can be used
 *       to promote an account (or itself) into the other.</li>
 *   <li>Only the configured application roles can be granted or revoked; Keycloak's own administrative
 *       roles can never be assigned through Prism.</li>
 *   <li>The last enabled ADMIN cannot be disabled or demoted, and administrators cannot disable or demote
 *       themselves.</li>
 *   <li>Passwords never pass through Prism: new users and resets go through Keycloak's emailed
 *       required-action links.</li>
 *   <li>Every change is audited with who did what to which account. No passwords, tokens or secrets.</li>
 *   <li>The caller always re-reads from Keycloak after a change, so the UI shows real state.</li>
 * </ul>
 *
 * The last-administrator check and the change it guards run under one lock. That is sufficient for a
 * single application instance; with several instances, serialize administrator changes operationally.
 */
@Service
public class KeycloakUserService {

    static final String ADMIN_ROLE = "ADMIN";
    static final String SYSTEM_ADMIN_ROLE = "SYSTEM_ADMIN";

    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9._@+-]{3,64}$");
    private static final Pattern EMAIL = Pattern.compile("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$");
    private static final int NAME_MAX = 100;
    /** The least Prism asks of a temporary password before Keycloak sees it. The realm's password policy stays authoritative and may ask for more. */
    static final int PASSWORD_MIN = 8;
    static final int PASSWORD_MAX = 128;
    private static final int RESET_LINK_LIFESPAN_SECONDS = 12 * 60 * 60;

    private final KeycloakAdminClient client;
    private final AuditEventService auditEventService;
    private final CurrentUserService currentUserService;
    private final OnboardingPolicy onboarding;
    private final Set<String> managedRoles;
    private final ReentrantLock adminChangeLock = new ReentrantLock();
    /** Usernames being created right now, so a double click or a second administrator cannot create the same account twice. */
    private final Set<String> creating = ConcurrentHashMap.newKeySet();

    public KeycloakUserService(
            KeycloakAdminClient client,
            AuditEventService auditEventService,
            CurrentUserService currentUserService,
            OnboardingPolicy onboarding,
            @Value("${prism.keycloak.admin.managed-roles:ADMIN,USER,VIEWER,SYSTEM_ADMIN}") String managedRoles
    ) {
        this.client = client;
        this.auditEventService = auditEventService;
        this.currentUserService = currentUserService;
        this.onboarding = onboarding;
        this.managedRoles = Arrays.stream(managedRoles.split(","))
                .map(String::trim)
                .filter(role -> !role.isEmpty())
                .map(role -> role.toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public boolean isConfigured() {
        return client.isConfigured();
    }

    /** Application roles administrators may assign, in display order. */
    public Set<String> managedRoles() {
        return java.util.Collections.unmodifiableSet(managedRoles);
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.canManageUsers(authentication)")
    public List<KeycloakUser> search(String query, int first, int max) {
        return client.searchUsers(query == null ? "" : query.trim(), Math.max(0, first), clamp(max, 1, 200));
    }

    @PreAuthorize("@access.canManageUsers(authentication)")
    public UserDetails getDetails(String userId) {
        requireId(userId);

        KeycloakUser user = client.getUser(userId);

        Set<String> roles = client.getUserRealmRoles(userId).stream()
                .map(KeycloakRole::name)
                .map(name -> name.toUpperCase(Locale.ROOT))
                .filter(managedRoles::contains)
                .collect(Collectors.toCollection(LinkedHashSet::new));

        List<KeycloakGroup> groups = client.getUserGroups(userId);

        return new UserDetails(user, roles, groups, organizationsOf(groups));
    }


    /** The organizations the signed-in administrator may place people in, for the dialog's choices. The service enforces the same rule. */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public Set<Organization> assignableOrganizations() {
        return callerOrganizations();
    }

    /** The application roles the signed-in administrator may grant: only an ADMIN grants ADMIN, only a SYSTEM_ADMIN grants SYSTEM_ADMIN. */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public Set<String> assignableRoles() {
        return managedRoles.stream()
                .filter(role -> !ADMIN_ROLE.equals(role) || currentUserService.isAdmin())
                .filter(role -> !SYSTEM_ADMIN_ROLE.equals(role) || currentUserService.isSystemAdmin())
                .collect(Collectors.toCollection(LinkedHashSet::new));
    }

    @PreAuthorize("@access.canManageUsers(authentication)")
    public List<KeycloakGroup> listGroups() {
        return client.listGroups();
    }

    // ------------------------------------------------------------------ changes

    /**
     * Creates an enabled account for a person: an organization and an application role are required, and nothing email-dependent
     * is put on the account unless {@link OnboardingPolicy} says so. A password is handled only when a system administrator supplies
     * the optional temporary password: it goes straight to Keycloak, is never stored, logged or audited, and sends no email.
     *
     * <ol>
     *   <li>Everything that can be checked first is checked first (input, roles, the organization group, a duplicate), so a
     *       mistake leaves nothing behind.</li>
     *   <li>The account is created. From here on a failure does not throw; it is reported in the result.</li>
     *   <li>Sign-in requirements, role, organization and the optional setup email are each done and reported separately.</li>
     * </ol>
     * An administrator who retries after a partial result must use {@link #completeSetup}; creating again is refused as a duplicate.
     *
     * Accounts without an organization (service accounts) are not created here: they are made in Keycloak by a realm administrator.
     */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public AccountSetupResult createUser(NewUser request, Organization organization, Set<String> roles, boolean sendSetupEmail) {
        return createUser(request, organization, roles, sendSetupEmail, null);
    }

    /** As above, optionally with a temporary password (system administrators only; blank means none). */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public AccountSetupResult createUser(NewUser request, Organization organization, Set<String> roles, boolean sendSetupEmail,
                                         String temporaryPassword) {
        NewUser user = validate(request);

        if (organization == null) {
            throw new KeycloakAdminException(Kind.INVALID, "Choose the organization the person belongs to: PRISM or BMS.");
        }

        Set<String> wanted = requireManaged(roles);

        if (wanted.isEmpty()) {
            throw new KeycloakAdminException(Kind.INVALID, "Choose an application role.");
        }

        if (user.username().toLowerCase(Locale.ROOT).startsWith("service-account-")) {
            throw new KeycloakAdminException(Kind.INVALID,
                    "Service accounts are created in Keycloak by a realm administrator, not through Create User.");
        }

        requireMayPlaceIn(EnumSet.of(organization));

        boolean hasPassword = temporaryPassword != null && !temporaryPassword.isEmpty();

        if (hasPassword) {
            // everything about the password that can be refused is refused before the account exists
            requirePasswordSetter();
            requireCredentialScope(EnumSet.of(organization));
            requireAcceptablePassword(temporaryPassword, user.username());
        }

        String key = user.username().toLowerCase(Locale.ROOT);

        if (!creating.add(key)) {
            throw new KeycloakAdminException(Kind.CONFLICT, "That account is already being created.");
        }

        try {
            // checked before the account exists, so a missing role or group in Keycloak leaves nothing half made
            resolveRoles(wanted);
            requireOrganizationGroup(organization);

            if (client.findUserByUsername(user.username()).isPresent()) {
                throw new KeycloakAdminException(Kind.CONFLICT, "An account named '" + user.username() + "' already exists. "
                        + "If an earlier attempt stopped part-way, open it from the list to finish its setup.");
            }

            boolean verified = onboarding.devMarkEmailVerified();
            String id = client.createUser(user, verified);

            audit("KEYCLOAK_USER_CREATED", "Created account '" + user.username() + "'", null, "ENABLED");

            if (verified) {
                audit("KEYCLOAK_DEV_EMAIL_MARKED_VERIFIED",
                        "Created '" + user.username() + "' with the email marked verified (development onboarding policy)", null, null);
            }

            List<Step> steps = new ArrayList<>();
            steps.add(new Step(StepName.ACCOUNT, Status.DONE, "Account created."));
            runSetupSteps(id, user.username(), organization, wanted, sendSetupEmail, hasPassword ? temporaryPassword : null, steps);

            return new AccountSetupResult(id, user.username(), steps);
        } finally {
            creating.remove(key);
        }
    }

    /**
     * Does again the steps after account creation, for an account that already exists: the retry after a partial result, and the
     * way to finish an account an earlier attempt left half made. Safe to repeat: a role already held or an organization already set
     * is left alone, and the email is only sent when asked for.
     */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public AccountSetupResult completeSetup(String userId, Organization organization, Set<String> roles, boolean sendSetupEmail) {
        requireId(userId);

        if (organization == null) {
            throw new KeycloakAdminException(Kind.INVALID, "Choose the organization the person belongs to: PRISM or BMS.");
        }

        Set<String> wanted = requireManaged(roles);
        KeycloakUser target = client.getUser(userId);

        // an authorization failure refuses the whole retry up front instead of showing up as one failed step among several
        Set<Organization> touched = EnumSet.noneOf(Organization.class);
        touched.addAll(organizationsOf(client.getUserGroups(userId)));
        touched.add(organization);
        requireMayPlaceIn(touched);

        List<Step> steps = new ArrayList<>();
        steps.add(new Step(StepName.ACCOUNT, Status.DONE, "Account exists."));
        runSetupSteps(userId, target.username(), organization, wanted, sendSetupEmail, null, steps);

        return new AccountSetupResult(userId, target.username(), steps);
    }

    private void runSetupSteps(String id, String username, Organization organization, Set<String> roles, boolean sendEmail,
                               String temporaryPassword, List<Step> steps) {
        steps.add(attempt(StepName.REQUIRED_ACTIONS, username, () -> {
            Set<String> actions = onboarding.accountActions();

            if (actions.isEmpty()) {
                return new Step(StepName.REQUIRED_ACTIONS, Status.SKIPPED, "None added. Nothing email-dependent is required at sign-in.");
            }

            client.setUserRequiredActions(id, actions);
            audit("KEYCLOAK_REQUIRED_ACTIONS_SET", "Set sign-in requirements " + actions + " on '" + username + "'", null, actions.toString());

            return new Step(StepName.REQUIRED_ACTIONS, Status.DONE, "Required at first sign-in: " + String.join(", ", actions) + ".");
        }));

        steps.add(attempt(StepName.ROLE, username, () -> {
            if (roles.isEmpty()) {
                return new Step(StepName.ROLE, Status.SKIPPED, "No role requested.");
            }

            Set<String> held = client.getUserRealmRoles(id).stream()
                    .map(r -> r.name().toUpperCase(Locale.ROOT))
                    .collect(Collectors.toSet());
            Set<String> missing = roles.stream().filter(r -> !held.contains(r)).collect(Collectors.toCollection(LinkedHashSet::new));

            if (missing.isEmpty()) {
                return new Step(StepName.ROLE, Status.DONE, "Already holds " + roles + ".");
            }

            client.addUserRealmRoles(id, resolveRoles(missing));
            audit("KEYCLOAK_ROLES_GRANTED", "Granted roles " + missing + " to '" + username + "'", null, missing.toString());

            return new Step(StepName.ROLE, Status.DONE, "Granted " + String.join(", ", missing) + ".");
        }));

        steps.add(attempt(StepName.ORGANIZATION, username, () -> {
            String message = assignOrganization(id, username, organization);

            return new Step(StepName.ORGANIZATION, Status.DONE, message);
        }));

        // the password is never kept for a retry: if this step fails the account page offers "Set Temporary Password"
        if (temporaryPassword == null) {
            steps.add(new Step(StepName.PASSWORD, Status.SKIPPED, "None set."));
        } else {
            steps.add(attempt(StepName.PASSWORD, username, () -> {
                requireMayManageCredentialsOf(id);
                client.resetPassword(id, temporaryPassword, true);
                audit("KEYCLOAK_PASSWORD_SET_TEMPORARY", "Set a temporary password for '" + username + "' (change required at next sign-in)", null, null);

                return new Step(StepName.PASSWORD, Status.DONE, "Set. The person must choose a new password at first sign-in. No email was sent.");
            }));
        }

        boolean earlierFailed = steps.stream().anyMatch(s -> s.status() == Status.FAILED);

        if (!sendEmail) {
            steps.add(new Step(StepName.EMAIL, Status.SKIPPED, "Not requested."));
        } else if (earlierFailed) {
            steps.add(new Step(StepName.EMAIL, Status.HELD, "Not sent yet because an earlier step failed. Retry once it is fixed."));
        } else {
            steps.add(attempt(StepName.EMAIL, username, () -> {
                client.sendActionsEmail(id, onboarding.emailActions(), RESET_LINK_LIFESPAN_SECONDS);
                audit("KEYCLOAK_SETUP_EMAIL_SENT", "Sent account setup email to '" + username + "'", null, null);

                return new Step(StepName.EMAIL, Status.DONE, "Sent to the address on the account.");
            }));
        }
    }

    /** Runs one setup step. A Keycloak failure becomes a FAILED step carrying its administrator-safe message, and is audited. */
    private Step attempt(StepName name, String username, java.util.function.Supplier<Step> action) {
        try {
            return action.get();
        } catch (KeycloakAdminException ex) {
            audit("KEYCLOAK_SETUP_STEP_FAILED", name.label() + " step failed for '" + username + "' (" + ex.getKind() + ")", null, null);

            String message = ex.getKind() == Kind.EMAIL_DELIVERY
                    ? ex.getMessage() + " The account itself is fine: set a temporary password for the person instead, or retry once Keycloak can send mail."
                    : name == StepName.PASSWORD
                    ? ex.getMessage() + " The account exists: use Set Temporary Password on its page to try again."
                    : ex.getMessage();

            return new Step(name, Status.FAILED, message);
        } catch (RuntimeException ex) {
            audit("KEYCLOAK_SETUP_STEP_FAILED", name.label() + " step failed for '" + username + "' (" + ex.getClass().getSimpleName() + ")", null, null);

            return new Step(name, Status.FAILED, "Unexpected error. The account exists; retry this step.");
        }
    }

    /**
     * Changes the organization of an existing account. {@code expectedCurrent} is what the administrator saw when they confirmed;
     * if the account has changed since, nothing is touched. The old membership is removed before the new one is added, so a failure
     * part-way leaves the account with no organization (no access), never with both.
     */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public void changeOrganization(String userId, Set<Organization> expectedCurrent, Organization newOrganization) {
        requireId(userId);

        if (newOrganization == null) {
            throw new KeycloakAdminException(Kind.INVALID, "Choose the organization the person belongs to: PRISM or BMS.");
        }

        if (isSelf(userId)) {
            throw new KeycloakAdminException(Kind.INVALID, "You cannot change the organization of your own account.");
        }

        adminChangeLock.lock();
        try {
            KeycloakUser target = client.getUser(userId);
            Set<Organization> current = organizationsOf(client.getUserGroups(userId));
            Set<Organization> seen = expectedCurrent == null || expectedCurrent.isEmpty()
                    ? EnumSet.noneOf(Organization.class)
                    : EnumSet.copyOf(expectedCurrent);

            if (!current.equals(seen)) {
                throw new KeycloakAdminException(Kind.CONFLICT,
                        "This account's organization changed since you opened it. Reopen the account and try again.");
            }

            // the same gates as for the account's roles: only an administrator touches administrators, only a system administrator system administrators
            if (holdsRole(userId, ADMIN_ROLE)) {
                requireAdminCaller();
            }

            if (holdsRole(userId, SYSTEM_ADMIN_ROLE)) {
                requireSystemAdminCaller();
            }

            assignOrganization(userId, target.username(), newOrganization);
        } finally {
            adminChangeLock.unlock();
        }
    }

    /** Whether the signed-in administrator may set temporary passwords, so the control can be shown. The service enforces the same rule. */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public boolean canSetTemporaryPasswords() {
        return currentUserService.isSystemAdmin();
    }

    /**
     * Sets a temporary password through Keycloak's credential reset: the person must choose a new one at next sign-in. Prism neither
     * stores nor logs nor audits the password, never reads an existing one, and sends no email. Keycloak's password policy is
     * authoritative: its refusal is shown. System administrators only; an administrator's account additionally needs an administrator,
     * and the person must be inside the caller's organizations.
     */
    @PreAuthorize("@access.canSetPasswords(authentication)")
    public void setTemporaryPassword(String userId, String password) {
        requireId(userId);
        requirePasswordSetter();

        KeycloakUser target = client.getUser(userId);

        requireAcceptablePassword(password, target.username());
        requireMayManageCredentialsOf(userId);

        client.resetPassword(userId, password, true);

        audit("KEYCLOAK_PASSWORD_SET_TEMPORARY", "Set a temporary password for '" + target.username() + "' (change required at next sign-in)", null, null);
    }

    private void requirePasswordSetter() {
        if (!currentUserService.isSystemAdmin()) {
            throw new AccessDeniedException("Only a system administrator can set a temporary password.");
        }
    }

    /** What Prism checks itself; none of these messages contains the password. */
    private static void requireAcceptablePassword(String password, String username) {
        if (password == null || password.isBlank()) {
            throw new KeycloakAdminException(Kind.INVALID, "Enter a temporary password.");
        }

        if (password.length() < PASSWORD_MIN) {
            throw new KeycloakAdminException(Kind.INVALID, "The password must be at least " + PASSWORD_MIN + " characters.");
        }

        if (password.length() > PASSWORD_MAX) {
            throw new KeycloakAdminException(Kind.INVALID, "The password must be at most " + PASSWORD_MAX + " characters.");
        }

        if (password.equalsIgnoreCase(username)) {
            throw new KeycloakAdminException(Kind.INVALID, "The password must not be the username.");
        }
    }

    /**
     * The organizations whose people the signed-in administrator may set credentials for: PRISM staff both, an administrator in BMS only
     * BMS, a system administrator in neither organization both, anyone else none. Stricter than placing people, because a credential
     * is a way into the account.
     */
    private Set<Organization> credentialScope() {
        if (currentUserService.isPrism()) {
            return EnumSet.allOf(Organization.class);
        }

        if (currentUserService.isBms()) {
            return EnumSet.of(Organization.BMS);
        }

        return currentUserService.isSystemAdmin() ? EnumSet.allOf(Organization.class) : EnumSet.noneOf(Organization.class);
    }

    /** A person in no organization (or in both) can only be reached by someone whose scope is every organization. */
    private void requireCredentialScope(Set<Organization> organizations) {
        Set<Organization> scope = credentialScope();
        boolean allowed = organizations.isEmpty() ? scope.size() == Organization.values().length : scope.containsAll(organizations);

        if (!allowed) {
            throw new KeycloakAdminException(Kind.INVALID, "Your account can only set passwords for people in "
                    + (scope.isEmpty() ? "no organization" : scope.stream().map(Organization::label).toList())
                    + ". Ask a PRISM administrator.");
        }
    }

    private void requireMayManageCredentialsOf(String userId) {
        if (isSelf(userId)) {
            throw new KeycloakAdminException(Kind.INVALID, "You cannot set a temporary password on your own account.");
        }

        // neither role implies the other: a system administrator who is not an administrator must not be able to take over an administrator
        if (holdsRole(userId, ADMIN_ROLE)) {
            requireAdminCaller();
        }

        requireCredentialScope(organizationsOf(client.getUserGroups(userId)));
    }

    /**
     * Puts the account in exactly this organization and no other. Removes first, adds second.
     *
     * @return what was done, for the setup result
     */
    private String assignOrganization(String userId, String username, Organization organization) {
        Set<Organization> current = organizationsOf(client.getUserGroups(userId));

        Set<Organization> touched = EnumSet.noneOf(Organization.class);
        touched.addAll(current);
        touched.add(organization);
        requireMayPlaceIn(touched);

        if (current.equals(EnumSet.of(organization))) {
            return "Already in " + organization.label() + ".";
        }

        KeycloakGroup wanted = requireOrganizationGroup(organization);
        String before = current.isEmpty() ? null : current.stream().map(Organization::label).collect(Collectors.joining(","));

        for (Organization other : current) {
            if (other != organization) {
                client.removeUserFromGroup(userId, requireOrganizationGroup(other).id());
                audit("KEYCLOAK_ORGANIZATION_REMOVED", "Removed '" + username + "' from organization " + other.label(), other.label(), null);
            }
        }

        if (!current.contains(organization)) {
            client.addUserToGroup(userId, wanted.id());
        }

        audit(before == null ? "KEYCLOAK_ORGANIZATION_ASSIGNED" : "KEYCLOAK_ORGANIZATION_CHANGED",
                (before == null ? "Placed '" : "Moved '") + username + "' in organization " + organization.label(),
                before, organization.label());

        return "Placed in " + organization.label() + " (group " + organization.groupPath() + ").";
    }

    /** The organizations the signed-in administrator may place people in: their own, and both for PRISM staff and system administrators. */
    private Set<Organization> callerOrganizations() {
        if (currentUserService.isSystemAdmin() || currentUserService.isPrism()) {
            return EnumSet.allOf(Organization.class);
        }

        return currentUserService.isBms() ? EnumSet.of(Organization.BMS) : EnumSet.noneOf(Organization.class);
    }

    /**
     * A BMS administrator must not be able to give anyone PRISM access, or take it away: that would let them create the PRISM
     * administrator their own account is not allowed to be. An administrator in neither organization places no one.
     */
    private void requireMayPlaceIn(Set<Organization> organizations) {
        if (!callerOrganizations().containsAll(organizations)) {
            throw new KeycloakAdminException(Kind.INVALID,
                    "Your account can only manage people in " + callerOrganizations().stream().map(Organization::label).toList()
                            + ". Ask a PRISM administrator or a system administrator.");
        }
    }

    private KeycloakGroup requireOrganizationGroup(Organization organization) {
        return client.listGroups().stream()
                .filter(g -> organization.groupPath().equals(g.path()))
                .findFirst()
                .orElseThrow(() -> new KeycloakAdminException(Kind.NOT_FOUND,
                        "The group " + organization.groupPath() + " does not exist in Keycloak. Create it in the realm first."));
    }

    private static Set<Organization> organizationsOf(List<KeycloakGroup> groups) {
        Set<Organization> organizations = EnumSet.noneOf(Organization.class);

        for (KeycloakGroup group : groups) {
            Organization.ofGroupPath(group.path()).ifPresent(organizations::add);
        }

        return organizations;
    }

    @PreAuthorize("@access.canManageUsers(authentication)")
    public void setEnabled(String userId, boolean enabled) {
        requireId(userId);

        adminChangeLock.lock();
        try {
            KeycloakUser target = client.getUser(userId);

            if (!enabled) {
                if (isSelf(userId)) {
                    throw new KeycloakAdminException(Kind.INVALID, "You cannot disable your own account.");
                }

                if (holdsRole(userId, ADMIN_ROLE)) {
                    requireAdminCaller();
                    requireAnotherEnabledHolder(ADMIN_ROLE, userId,
                            "This is the last enabled administrator. Make another account an administrator first.");
                }

                // 10162026 SYSTEM_ADMIN accounts: only a system administrator may disable one, and never the last.
                if (holdsRole(userId, SYSTEM_ADMIN_ROLE)) {
                    requireSystemAdminCaller();
                    requireAnotherEnabledHolder(SYSTEM_ADMIN_ROLE, userId,
                            "This is the last enabled system administrator. Make another account a system administrator first.");
                }
            }

            if (target.isEnabled() == enabled) {
                return;
            }

            client.setUserEnabled(userId, enabled);

            audit(enabled ? "KEYCLOAK_USER_ENABLED" : "KEYCLOAK_USER_DISABLED",
                    (enabled ? "Enabled" : "Disabled") + " account '" + target.username() + "'",
                    enabled ? "DISABLED" : "ENABLED",
                    enabled ? "ENABLED" : "DISABLED");
        } finally {
            adminChangeLock.unlock();
        }
    }

    @PreAuthorize("@access.canManageUsers(authentication)")
    public void grantRole(String userId, String role) {
        requireId(userId);
        String roleName = requireManagedRole(role);

        KeycloakUser target = client.getUser(userId);

        if (holdsRole(userId, roleName)) {
            return;
        }

        client.addUserRealmRoles(userId, resolveRoles(Set.of(roleName)));

        audit("KEYCLOAK_ROLE_GRANTED", "Granted role " + roleName + " to '" + target.username() + "'", null, roleName);
    }

    @PreAuthorize("@access.canManageUsers(authentication)")
    public void revokeRole(String userId, String role) {
        requireId(userId);
        String roleName = requireManagedRole(role);

        adminChangeLock.lock();
        try {
            KeycloakUser target = client.getUser(userId);

            if (!holdsRole(userId, roleName)) {
                return;
            }

            if (ADMIN_ROLE.equals(roleName)) {
                if (isSelf(userId)) {
                    throw new KeycloakAdminException(
                            Kind.INVALID, "You cannot remove the administrator role from your own account.");
                }

                requireAnotherEnabledHolder(ADMIN_ROLE, userId,
                        "This is the last enabled administrator. Make another account an administrator first.");
            }

            if (SYSTEM_ADMIN_ROLE.equals(roleName)) {
                if (isSelf(userId)) {
                    throw new KeycloakAdminException(
                            Kind.INVALID, "You cannot remove the system administrator role from your own account.");
                }

                requireAnotherEnabledHolder(SYSTEM_ADMIN_ROLE, userId,
                        "This is the last enabled system administrator. Make another account a system administrator first.");
            }

            client.removeUserRealmRoles(userId, resolveRoles(Set.of(roleName)));

            audit("KEYCLOAK_ROLE_REVOKED", "Revoked role " + roleName + " from '" + target.username() + "'", roleName, null);
        } finally {
            adminChangeLock.unlock();
        }
    }

    @PreAuthorize("@access.canManageUsers(authentication)")
    public void addToGroup(String userId, String groupId) {
        requireId(userId);
        KeycloakGroup group = requireGroup(groupId);
        requireNotOrganizationGroup(group);
        KeycloakUser target = client.getUser(userId);

        client.addUserToGroup(userId, groupId);

        audit("KEYCLOAK_GROUP_ADDED", "Added '" + target.username() + "' to group " + group.path(), null, group.path());
    }

    @PreAuthorize("@access.canManageUsers(authentication)")
    public void removeFromGroup(String userId, String groupId) {
        requireId(userId);
        KeycloakGroup group = requireGroup(groupId);
        requireNotOrganizationGroup(group);
        KeycloakUser target = client.getUser(userId);

        client.removeUserFromGroup(userId, groupId);

        audit("KEYCLOAK_GROUP_REMOVED", "Removed '" + target.username() + "' from group " + group.path(), group.path(), null);
    }

    /** Emails the user a link to choose a new password. Prism never sees or sets a password. */
    @PreAuthorize("@access.canManageUsers(authentication)")
    public void sendPasswordReset(String userId) {
        requireId(userId);

        KeycloakUser target = client.getUser(userId);

        if (!target.isEnabled()) {
            throw new KeycloakAdminException(Kind.INVALID, "Enable the account before sending a password reset.");
        }

        if (target.email() == null || target.email().isBlank()) {
            throw new KeycloakAdminException(Kind.INVALID, "This account has no email address to send the reset to.");
        }

        client.sendActionsEmail(userId, List.of("UPDATE_PASSWORD"), RESET_LINK_LIFESPAN_SECONDS);

        audit("KEYCLOAK_PASSWORD_RESET_SENT", "Sent password reset email to '" + target.username() + "'", null, null);
    }

    // ------------------------------------------------------------------ rules

    private void requireAnotherEnabledHolder(String role, String excludingUserId, String message) {
        boolean another = client.listUsersWithRealmRole(role).stream()
                .filter(KeycloakUser::isEnabled)
                .anyMatch(user -> !excludingUserId.equals(user.id()));

        if (!another) {
            throw new KeycloakAdminException(Kind.INVALID, message);
        }
    }

    /** ADMIN must not be able to grant, revoke or disable the role that gates integration and health configuration. */
    private void requireSystemAdminCaller() {
        if (!currentUserService.isSystemAdmin()) {
            throw new KeycloakAdminException(
                    Kind.INVALID, "Only a system administrator can change system administrator accounts.");
        }
    }

    /** A system administrator who is not also an ADMIN must not be able to create, remove or disable administrators. */
    private void requireAdminCaller() {
        if (!currentUserService.isAdmin()) {
            throw new KeycloakAdminException(
                    Kind.INVALID, "Only an administrator can change administrator accounts.");
        }
    }

    private boolean holdsRole(String userId, String roleName) {
        return client.getUserRealmRoles(userId).stream()
                .anyMatch(role -> roleName.equalsIgnoreCase(role.name()));
    }

    private boolean isSelf(String userId) {
        return currentUserService.getUserId().map(userId::equals).orElse(false);
    }

    private NewUser validate(NewUser request) {
        if (request == null) {
            throw new KeycloakAdminException(Kind.INVALID, "User details are required.");
        }

        String username = trim(request.username());
        String email = trim(request.email());
        String first = trim(request.firstName());
        String last = trim(request.lastName());

        if (!USERNAME.matcher(username).matches()) {
            throw new KeycloakAdminException(
                    Kind.INVALID,
                    "Username must be 3-64 characters: letters, digits and . _ @ + -"
            );
        }

        if (!EMAIL.matcher(email).matches() || email.length() > 254) {
            throw new KeycloakAdminException(Kind.INVALID, "A valid email address is required.");
        }

        if (first.length() > NAME_MAX || last.length() > NAME_MAX) {
            throw new KeycloakAdminException(Kind.INVALID, "Names must be at most " + NAME_MAX + " characters.");
        }

        return new NewUser(username, email, first, last);
    }

    private Set<String> requireManaged(Set<String> roles) {
        Set<String> wanted = new LinkedHashSet<>();

        if (roles != null) {
            for (String role : roles) {
                wanted.add(requireManagedRole(role));
            }
        }

        return wanted;
    }

    /** Only configured application roles; never Keycloak administrative roles. */
    private String requireManagedRole(String role) {
        String name = role == null ? "" : role.trim().toUpperCase(Locale.ROOT);

        if (!managedRoles.contains(name)) {
            throw new KeycloakAdminException(Kind.INVALID, "'" + role + "' is not an assignable application role.");
        }

        if (SYSTEM_ADMIN_ROLE.equals(name)) {
            requireSystemAdminCaller();
        }

        if (ADMIN_ROLE.equals(name)) {
            requireAdminCaller();
        }

        return name;
    }

    private List<KeycloakRole> resolveRoles(Set<String> names) {
        List<KeycloakRole> realmRoles = client.listRealmRoles();

        return names.stream()
                .map(name -> realmRoles.stream()
                        .filter(role -> name.equalsIgnoreCase(role.name()))
                        .findFirst()
                        .orElseThrow(() -> new KeycloakAdminException(
                                Kind.NOT_FOUND, "Role " + name + " does not exist in Keycloak.")))
                .toList();
    }

    /** Organization membership has one door (changeOrganization): the generic group controls could put an account in both. */
    private static void requireNotOrganizationGroup(KeycloakGroup group) {
        if (Organization.isOrganizationPath(group.path())) {
            throw new KeycloakAdminException(Kind.INVALID,
                    "Organization membership is changed with the Organization control, which keeps an account in exactly one.");
        }
    }

    /** Group ids come from the UI; only ids that really exist in the realm are accepted. */
    private KeycloakGroup requireGroup(String groupId) {
        requireId(groupId);

        return client.listGroups().stream()
                .filter(group -> groupId.equals(group.id()))
                .findFirst()
                .orElseThrow(() -> new KeycloakAdminException(Kind.NOT_FOUND, "That group does not exist."));
    }

    private void requireId(String id) {
        if (id == null || id.isBlank() || id.length() > 100) {
            throw new KeycloakAdminException(Kind.INVALID, "An identifier is required.");
        }
    }

    private void audit(String type, String message, String oldValue, String newValue) {
        auditEventService.logEvent(
                null,
                type,
                message,
                oldValue,
                newValue,
                currentUserService.getUsername(),
                false
        );
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    /** {@code organizations} is normally one; none or two marks an account that needs attention. */
    public record UserDetails(KeycloakUser user, Set<String> roles, List<KeycloakGroup> groups, Set<Organization> organizations) {
    }

}
