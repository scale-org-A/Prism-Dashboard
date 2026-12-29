package com.bms.processing.keycloak;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

/**
 * Minimal views of the Keycloak Admin API resources Prism uses. Unknown fields are ignored so
 * Keycloak upgrades that add fields do not break parsing.
 */
public final class KeycloakModels {

    private KeycloakModels() {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record KeycloakUser(
            String id,
            String username,
            String email,
            String firstName,
            String lastName,
            Boolean enabled,
            Boolean emailVerified,
            Long createdTimestamp
    ) {
        public boolean isEnabled() {
            return Boolean.TRUE.equals(enabled);
        }

        public String displayName() {
            String name = ((firstName == null ? "" : firstName) + " " + (lastName == null ? "" : lastName)).trim();
            return name.isEmpty() ? username : name;
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record KeycloakRole(String id, String name) {
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    public record KeycloakGroup(String id, String name, String path, java.util.List<KeycloakGroup> subGroups) {
    }

    /** What an administrator may enter when creating an account. Never contains a password. */
    public record NewUser(String username, String email, String firstName, String lastName) {
    }

}
