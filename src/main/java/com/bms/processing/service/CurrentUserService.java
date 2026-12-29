package com.bms.processing.service;

import com.bms.processing.config.KeycloakAuthorityMapper;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;

import java.util.Optional;
import java.util.Set;

@Service
public class CurrentUserService {

    public String getUsername() {
        Authentication authentication = getAuthentication();

        if (authentication == null || authentication.getName() == null) {
            return "system";
        }

        return authentication.getName();
    }

    /**
     * The stable Keycloak user id (the token's {@code sub}). Use this, not the display or login name,
     * to key anything stored per user: names can change, the subject cannot.
     */
    public Optional<String> getUserId() {
        Authentication authentication = getAuthentication();

        if (authentication != null
                && authentication.getPrincipal() instanceof OidcUser oidcUser
                && oidcUser.getSubject() != null
                && !oidcUser.getSubject().isBlank()) {
            return Optional.of(oidcUser.getSubject());
        }

        return Optional.empty();
    }

    /**
     * The identity under which this person is recorded in tasks and assignments: the Keycloak subject, or, for an
     * account that has none (tests, non-OIDC logins), the login name. Matches {@link UserDirectoryService}.
     */
    public String getActorId() {
        return getUserId().orElseGet(this::getUsername);
    }

    /** Normalized Keycloak group names (organization membership), e.g. "BMS". */
    public Set<String> getOrganizationGroups() {
        Authentication authentication = getAuthentication();

        return authentication == null
                ? Set.of()
                : KeycloakAuthorityMapper.groupNames(authentication.getAuthorities());
    }

    public boolean isBms() {
        return hasAuthority("GROUP_BMS") || hasAuthority("ROLE_BMS");
    }

    public boolean isPrism() {
        return hasAuthority("GROUP_PRISM") || hasAuthority("ROLE_PRISM");
    }

    public boolean isAdmin() {
        return hasAuthority("ROLE_ADMIN");
    }

    public boolean isSystemAdmin() {
        return hasAuthority("ROLE_SYSTEM_ADMIN");
    }

    public boolean isUser() {
        return hasAuthority("ROLE_USER");
    }

    public boolean isViewer() {
        return hasAuthority("ROLE_VIEWER");
    }

    public boolean canEdit() {
        return isAdmin() || isUser();
    }

    public boolean canDownloadFiles() {
        return isAdmin() || isUser() || isViewer();
    }

    public boolean canManageNotifications() {
        return isAdmin() && isPrism();
    }

    public boolean canManageDicom() {
        return isAdmin() && isPrism();
    }

    private boolean hasAuthority(String authority) {
        Authentication authentication = getAuthentication();

        if (authentication == null) {
            return false;
        }
        
        return authentication.getAuthorities().stream()
                .anyMatch(grantedAuthority ->
                        authority.equals(grantedAuthority.getAuthority())
                );
    }

    private Authentication getAuthentication() {
        return SecurityContextHolder.getContext().getAuthentication();
    }
}