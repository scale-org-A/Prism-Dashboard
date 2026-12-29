package com.bms.processing.keycloak;

import com.bms.processing.keycloak.KeycloakModels.KeycloakGroup;
import com.bms.processing.keycloak.KeycloakModels.KeycloakRole;
import com.bms.processing.keycloak.KeycloakModels.KeycloakUser;
import com.bms.processing.keycloak.KeycloakModels.NewUser;

import java.util.List;
import java.util.Set;

/**
 * Operations Prism needs from the supported Keycloak Admin REST API. Every call is made server side
 * with a service-account token that never leaves the application.
 */
public interface KeycloakAdminClient {

    /** False when no service-account credentials are configured. */
    boolean isConfigured();

    List<KeycloakUser> searchUsers(String search, int first, int max);

    KeycloakUser getUser(String userId);

    /** The account whose username is exactly this one (case-insensitive, as Keycloak stores it), if any. */
    java.util.Optional<KeycloakUser> findUserByUsername(String username);

    /**
     * Creates an enabled account with no password and no required actions.
     * {@code emailVerified} is true only under the development onboarding policy.
     *
     * @return the new user's id
     */
    String createUser(NewUser user, boolean emailVerified);

    /** Replaces the required actions stored on the account (an empty set clears them). */
    void setUserRequiredActions(String userId, Set<String> requiredActions);


    /**
     * Sets the account's password through Keycloak's credential reset. {@code temporary} makes Keycloak require a new password at the next
     * sign-in. The password is sent to Keycloak and nowhere else.
     */
    void resetPassword(String userId, String password, boolean temporary);

    void setUserEnabled(String userId, boolean enabled);

    List<KeycloakRole> listRealmRoles();

    List<KeycloakRole> getUserRealmRoles(String userId);

    void addUserRealmRoles(String userId, List<KeycloakRole> roles);

    void removeUserRealmRoles(String userId, List<KeycloakRole> roles);

    /** Users that hold the realm role directly. */
    List<KeycloakUser> listUsersWithRealmRole(String roleName);

    List<KeycloakGroup> listGroups();

    List<KeycloakGroup> getUserGroups(String userId);

    void addUserToGroup(String userId, String groupId);

    void removeUserFromGroup(String userId, String groupId);

    /** Asks Keycloak to email the user a link for the given required actions (e.g. UPDATE_PASSWORD). */
    void sendActionsEmail(String userId, List<String> actions, int lifespanSeconds);
}
