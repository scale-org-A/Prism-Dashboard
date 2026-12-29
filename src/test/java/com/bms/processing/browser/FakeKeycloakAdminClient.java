package com.bms.processing.browser;

import com.bms.processing.keycloak.KeycloakAdminClient;
import com.bms.processing.keycloak.KeycloakAdminException;
import com.bms.processing.keycloak.KeycloakAdminException.Kind;
import com.bms.processing.keycloak.KeycloakModels.KeycloakGroup;
import com.bms.processing.keycloak.KeycloakModels.KeycloakRole;
import com.bms.processing.keycloak.KeycloakModels.KeycloakUser;
import com.bms.processing.keycloak.KeycloakModels.NewUser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.stream.Collectors;

/**
 * A stand-in for Keycloak's Admin API in the browser tests. Nothing here talks to a network. It behaves like the parts of Keycloak 26
 * Prism uses (users, realm roles, groups, required actions, the execute-actions email) and lets a test make any one of those calls
 * fail, so partial success and a missing mail server can be shown to a real browser.
 *
 * Off by default ({@link #configured}): the Users page then says user management is not configured, as it does without credentials.
 */
public class FakeKeycloakAdminClient implements KeycloakAdminClient {

    private final Map<String, KeycloakUser> users = new LinkedHashMap<>();
    private final Map<String, Set<String>> roles = new LinkedHashMap<>();
    private final Map<String, KeycloakGroup> groups = new LinkedHashMap<>();
    private final Map<String, Set<String>> memberships = new LinkedHashMap<>();
    private final Map<String, Set<String>> requiredActions = new LinkedHashMap<>();
    private final Map<String, Boolean> emailVerified = new LinkedHashMap<>();
    private final Map<String, KeycloakAdminException> failures = new ConcurrentHashMap<>();
    private final List<String> emails = new ArrayList<>();
    private final Map<String, String> passwords = new LinkedHashMap<>();
    private final Map<String, Boolean> passwordTemporary = new LinkedHashMap<>();
    private final Map<String, String> roleIds = new LinkedHashMap<>();

    public volatile boolean configured;

    public FakeKeycloakAdminClient() {
        reset();
    }

    public synchronized void reset() {
        users.clear();
        roles.clear();
        groups.clear();
        memberships.clear();
        requiredActions.clear();
        emailVerified.clear();
        failures.clear();
        emails.clear();
        passwords.clear();
        passwordTemporary.clear();
        roleIds.clear();
        configured = false;

        for (String role : List.of("ADMIN", "USER", "VIEWER", "SYSTEM_ADMIN")) {
            roleIds.put(role, "role-" + role);
        }

        groups.put("g-prism", new KeycloakGroup("g-prism", "PRISM", "/PRISM", null));
        groups.put("g-bms", new KeycloakGroup("g-bms", "BMS", "/BMS", null));
        groups.put("g-lab", new KeycloakGroup("g-lab", "Lab", "/Lab", null));
    }

    // ------------------------------------------------------------------ knobs for tests

    public synchronized String seedUser(String username, String email, boolean verified, String group, String... roleNames) {
        String id = UUID.randomUUID().toString();
        users.put(id, new KeycloakUser(id, username, email, "Seed", "Person", true, verified, 0L));
        roles.put(id, new LinkedHashSet<>(List.of(roleNames)));
        memberships.put(id, group == null ? new LinkedHashSet<>() : new LinkedHashSet<>(List.of(group)));
        emailVerified.put(id, verified);

        return id;
    }

    /** The named call throws this from now on, until {@link #clearFailures()}. Names are the interface method names. */
    public void failOn(String operation, KeycloakAdminException failure) {
        failures.put(operation, failure);
    }

    public void clearFailures() {
        failures.clear();
    }

    public synchronized Optional<KeycloakUser> find(String username) {
        return users.values().stream().filter(u -> u.username().equalsIgnoreCase(username)).findFirst();
    }

    public synchronized long count(String username) {
        return users.values().stream().filter(u -> u.username().equalsIgnoreCase(username)).count();
    }

    public synchronized Set<String> groupPathsOf(String userId) {
        return memberships.getOrDefault(userId, Set.of()).stream().map(g -> groups.get(g).path()).collect(Collectors.toCollection(LinkedHashSet::new));
    }

    public synchronized Set<String> roleNamesOf(String userId) {
        return new LinkedHashSet<>(roles.getOrDefault(userId, Set.of()));
    }

    public synchronized Set<String> requiredActionsOf(String userId) {
        return new LinkedHashSet<>(requiredActions.getOrDefault(userId, Set.of()));
    }

    public synchronized Boolean emailVerifiedOf(String userId) {
        return emailVerified.get(userId);
    }

    /** What Keycloak was last given for this account, or null. */
    public synchronized String passwordOf(String userId) {
        return passwords.get(userId);
    }

    public synchronized Boolean passwordWasTemporary(String userId) {
        return passwordTemporary.get(userId);
    }

    public synchronized int emailsSent() {
        return emails.size();
    }

    // ------------------------------------------------------------------ KeycloakAdminClient

    private void failIf(String operation) {
        KeycloakAdminException failure = failures.get(operation);

        if (failure != null) {
            throw failure;
        }
    }

    @Override
    public boolean isConfigured() {
        return configured;
    }

    @Override
    public synchronized List<KeycloakUser> searchUsers(String search, int first, int max) {
        failIf("searchUsers");
        String q = search == null ? "" : search.toLowerCase();

        return users.values().stream()
                .filter(u -> q.isEmpty() || u.username().toLowerCase().contains(q) || String.valueOf(u.email()).toLowerCase().contains(q))
                .toList();
    }

    @Override
    public synchronized KeycloakUser getUser(String userId) {
        failIf("getUser");
        KeycloakUser user = users.get(userId);

        if (user == null) {
            throw new KeycloakAdminException(Kind.NOT_FOUND, "Keycloak could not find that item.");
        }

        return user;
    }

    @Override
    public synchronized Optional<KeycloakUser> findUserByUsername(String username) {
        return find(username);
    }

    @Override
    public synchronized String createUser(NewUser user, boolean verified) {
        failIf("createUser");

        if (find(user.username()).isPresent()) {
            throw new KeycloakAdminException(Kind.CONFLICT, "A user with that username or email already exists.");
        }

        String id = UUID.randomUUID().toString();
        users.put(id, new KeycloakUser(id, user.username(), user.email(), user.firstName(), user.lastName(), true, verified, 0L));
        roles.put(id, new LinkedHashSet<>());
        emailVerified.put(id, verified);

        return id;
    }

    @Override
    public synchronized void setUserRequiredActions(String userId, Set<String> actions) {
        failIf("setUserRequiredActions");
        requiredActions.put(userId, new LinkedHashSet<>(actions));
    }

    /** Stands in for the realm's password policy: at least one digit. Anything else is Prism's own rule. */
    @Override
    public synchronized void resetPassword(String userId, String password, boolean temporary) {
        failIf("resetPassword");
        getUser(userId);

        if (password.chars().noneMatch(Character::isDigit)) {
            throw new KeycloakAdminException(Kind.PASSWORD_POLICY, "Keycloak rejected the password: Invalid password: must contain at least 1 numerical digits.");
        }

        passwords.put(userId, password);
        passwordTemporary.put(userId, temporary);
    }

    @Override
    public synchronized void setUserEnabled(String userId, boolean enabled) {
        KeycloakUser u = getUser(userId);
        users.put(userId, new KeycloakUser(u.id(), u.username(), u.email(), u.firstName(), u.lastName(), enabled, u.emailVerified(), u.createdTimestamp()));
    }

    @Override
    public synchronized List<KeycloakRole> listRealmRoles() {
        return roleIds.entrySet().stream().map(e -> new KeycloakRole(e.getValue(), e.getKey())).toList();
    }

    @Override
    public synchronized List<KeycloakRole> getUserRealmRoles(String userId) {
        failIf("getUserRealmRoles");
        return roles.getOrDefault(userId, Set.of()).stream().map(r -> new KeycloakRole(roleIds.get(r), r)).toList();
    }

    @Override
    public synchronized void addUserRealmRoles(String userId, List<KeycloakRole> toAdd) {
        failIf("addUserRealmRoles");
        toAdd.forEach(r -> roles.computeIfAbsent(userId, k -> new LinkedHashSet<>()).add(r.name()));
    }

    @Override
    public synchronized void removeUserRealmRoles(String userId, List<KeycloakRole> toRemove) {
        toRemove.forEach(r -> roles.getOrDefault(userId, new LinkedHashSet<>()).remove(r.name()));
    }

    @Override
    public synchronized List<KeycloakUser> listUsersWithRealmRole(String roleName) {
        return users.values().stream().filter(u -> roles.getOrDefault(u.id(), Set.of()).contains(roleName)).toList();
    }

    @Override
    public synchronized List<KeycloakGroup> listGroups() {
        return new ArrayList<>(groups.values());
    }

    @Override
    public synchronized List<KeycloakGroup> getUserGroups(String userId) {
        return memberships.getOrDefault(userId, Set.of()).stream().map(groups::get).toList();
    }

    @Override
    public synchronized void addUserToGroup(String userId, String groupId) {
        failIf("addUserToGroup");
        memberships.computeIfAbsent(userId, k -> new LinkedHashSet<>()).add(groupId);
    }

    @Override
    public synchronized void removeUserFromGroup(String userId, String groupId) {
        failIf("removeUserFromGroup");
        memberships.getOrDefault(userId, new LinkedHashSet<>()).remove(groupId);
    }

    @Override
    public synchronized void sendActionsEmail(String userId, List<String> actions, int lifespanSeconds) {
        failIf("sendActionsEmail");
        emails.add(userId + ":" + String.join(",", actions));
    }
}
