package com.bms.processing.config;

import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Turns Keycloak token claims into Spring authorities. One implementation is shared by the OIDC login
 * flow and the JWT converter so both interpret tokens identically.
 *
 * <ul>
 *   <li>Realm roles become {@code ROLE_<NAME>} (for example {@code ROLE_ADMIN}).</li>
 *   <li>Groups become {@code GROUP_<NAME>}. Keycloak emits full paths ({@code /BMS}) unless the mapper is set
 *       to short names, so a leading slash is removed; a nested group {@code /orgs/bms} becomes
 *       {@code GROUP_ORGS/BMS}. Matching is case-insensitive.</li>
 * </ul>
 *
 * Groups express organization membership. They are made available to code but are deliberately not
 * used to restrict patient visibility yet.
 */
public final class KeycloakAuthorityMapper {

    public static final String ROLE_PREFIX = "ROLE_";
    public static final String GROUP_PREFIX = "GROUP_";

    private KeycloakAuthorityMapper() {
    }

    public static Set<GrantedAuthority> map(Collection<String> groups, Map<String, Object> realmAccess) {
        Set<GrantedAuthority> authorities = new LinkedHashSet<>();

        if (groups != null) {
            for (String group : groups) {
                normalizeGroup(group).ifPresent(name ->
                        authorities.add(new SimpleGrantedAuthority(GROUP_PREFIX + name)));
            }
        }

        if (realmAccess != null && realmAccess.get("roles") instanceof Collection<?> roles) {
            for (Object role : roles) {
                if (role instanceof String roleName && !roleName.isBlank()) {
                    authorities.add(new SimpleGrantedAuthority(
                            ROLE_PREFIX + roleName.trim().toUpperCase(Locale.ROOT)));
                }
            }
        }

        return authorities;
    }

    /** "/Orgs/BMS " -> "ORGS/BMS"; blank or null -> empty. */
    public static Optional<String> normalizeGroup(String raw) {
        if (raw == null) {
            return Optional.empty();
        }

        String name = raw.trim();

        while (name.startsWith("/")) {
            name = name.substring(1);
        }

        while (name.endsWith("/")) {
            name = name.substring(0, name.length() - 1);
        }

        return name.isEmpty() ? Optional.empty() : Optional.of(name.toUpperCase(Locale.ROOT));
    }

    /** Group names (normalized, without prefix) among the given authorities. */
    public static Set<String> groupNames(Collection<? extends GrantedAuthority> authorities) {
        Set<String> names = new LinkedHashSet<>();

        for (GrantedAuthority authority : authorities) {
            String value = authority.getAuthority();

            if (value != null && value.startsWith(GROUP_PREFIX)) {
                names.add(value.substring(GROUP_PREFIX.length()));
            }
        }

        return names;
    }

    @SuppressWarnings("unchecked")
    public static Set<GrantedAuthority> fromClaims(Map<String, Object> claims) {
        Object groups = claims.get("groups");
        Object realmAccess = claims.get("realm_access");

        return map(
                groups instanceof List<?> list ? (List<String>) list.stream()
                        .filter(String.class::isInstance).toList() : null,
                realmAccess instanceof Map<?, ?> map ? (Map<String, Object>) map : null
        );
    }
}
