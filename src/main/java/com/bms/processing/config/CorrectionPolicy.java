package com.bms.processing.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Who may open and close completed-case corrections.
 *
 * No clinical approval policy has been established for corrections, so the default is the most
 * conservative option: administrators only. Both lists are configuration, not code:
 * {@code prism.corrections.request-roles} and {@code prism.corrections.resolve-roles}
 * (comma-separated Keycloak role names, e.g. {@code ADMIN,USER}). Referenced from
 * {@code @PreAuthorize} as {@code @correctionPolicy}.
 */
@Component("correctionPolicy")
public class CorrectionPolicy {

    private final Set<String> requestRoles;
    private final Set<String> resolveRoles;

    public CorrectionPolicy(
            @Value("${prism.corrections.request-roles:ADMIN}") String requestRoles,
            @Value("${prism.corrections.resolve-roles:ADMIN}") String resolveRoles
    ) {
        this.requestRoles = parse(requestRoles);
        this.resolveRoles = parse(resolveRoles);
    }

    public boolean canRequest(Authentication authentication) {
        return hasAny(authentication, requestRoles);
    }

    public boolean canResolve(Authentication authentication) {
        return hasAny(authentication, resolveRoles);
    }

    private static boolean hasAny(Authentication authentication, Set<String> roles) {
        if (authentication == null || !authentication.isAuthenticated()) {
            return false;
        }

        for (GrantedAuthority authority : authentication.getAuthorities()) {
            if (roles.contains(authority.getAuthority())) {
                return true;
            }
        }

        return false;
    }

    private static Set<String> parse(String roles) {
        return Arrays.stream(roles.split(","))
                .map(String::trim)
                .filter(role -> !role.isEmpty())
                .map(role -> "ROLE_" + role.toUpperCase())
                .collect(Collectors.toUnmodifiableSet());
    }
}
