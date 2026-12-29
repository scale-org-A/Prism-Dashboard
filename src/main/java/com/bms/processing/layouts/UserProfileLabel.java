package com.bms.processing.layouts;

import org.springframework.security.core.GrantedAuthority;

import java.util.Collection;
import java.util.Set;

/**
 * 10202026 The words shown under the signed-in person's name in the sidebar, worked out from the authorities that
 * {@code KeycloakAuthorityMapper} already derived from the token (roles as {@code ROLE_*}, groups as {@code GROUP_*}).
 *
 * <p>Presentation only: nothing here grants, removes or decides access. Organization comes from group membership alone
 * (the same two names the access rules read: {@code BMS} and {@code PRISM}); it is never guessed from a user name or an
 * e-mail address. A person in both organizations, or in neither, gets the role alone rather than a guessed organization.
 *
 * <p>Role precedence: SYSTEM_ADMIN, then ADMIN, then USER, then VIEWER. A system administrator is shown as one regardless of
 * organization; a viewer is shown as a viewer regardless of organization.
 */
public final class UserProfileLabel {

    /** What to show, and a longer explanation for the tooltip / assistive technology. */
    public record Label(String text, String detail) {
    }

    private static final String ROLE_SYSTEM_ADMIN = "ROLE_SYSTEM_ADMIN";
    private static final String ROLE_ADMIN = "ROLE_ADMIN";
    private static final String ROLE_USER = "ROLE_USER";
    private static final String ROLE_VIEWER = "ROLE_VIEWER";

    private UserProfileLabel() {
    }

    public static Label of(Collection<? extends GrantedAuthority> authorities) {
        Set<String> held = authorities == null
                ? Set.of()
                : authorities.stream().map(GrantedAuthority::getAuthority).filter(a -> a != null).collect(java.util.stream.Collectors.toSet());

        return ofNames(held);
    }

    public static Label ofNames(Set<String> held) {
        if (held.contains(ROLE_SYSTEM_ADMIN)) {
            return new Label("System Admin", "System administrator");
        }

        boolean bms = held.contains("GROUP_BMS") || held.contains("ROLE_BMS");
        boolean prism = held.contains("GROUP_PRISM") || held.contains("ROLE_PRISM");

        // exactly one organization is named, or none: two organizations is ambiguous, so none is claimed
        String organization = bms == prism ? null : bms ? "BMS" : "Prism";
        String organizationNote = bms && prism ? " (member of more than one organization)" : "";

        if (held.contains(ROLE_ADMIN)) {
            return build(organization, "Admin", organizationNote);
        }

        if (held.contains(ROLE_USER)) {
            return build(organization, "User", organizationNote);
        }

        if (held.contains(ROLE_VIEWER)) {
            return new Label("Viewer", "Read-only access");
        }

        // no application role: say what is known (an organization) and nothing more
        return organization == null
                ? new Label("No role assigned", "No application role" + organizationNote)
                : new Label(organization + " Member", "No application role in " + organization);
    }

    private static Label build(String organization, String role, String note) {
        return organization == null
                ? new Label(role, role + note)
                : new Label(organization + " " + role, organization + " " + role);
    }
}
