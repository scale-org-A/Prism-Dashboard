package com.bms.processing.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KeycloakAuthorityMapperTest {

    private Set<String> names(Set<GrantedAuthority> authorities) {
        return authorities.stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }

    @Test
    void realmRolesBecomeUpperCaseRoleAuthorities() {
        var authorities = KeycloakAuthorityMapper.map(null, Map.of("roles", List.of("admin", "User", " viewer ")));

        assertEquals(Set.of("ROLE_ADMIN", "ROLE_USER", "ROLE_VIEWER"), names(authorities));
    }

    @Test
    void groupsBecomeGroupAuthoritiesWithOrWithoutKeycloakFullPathSlash() {
        var authorities = KeycloakAuthorityMapper.map(List.of("/BMS", "prism", "  /Orgs/Clinic-A/ "), null);

        assertEquals(Set.of("GROUP_BMS", "GROUP_PRISM", "GROUP_ORGS/CLINIC-A"), names(authorities));
    }

    @Test
    void blankAndMalformedEntriesAreIgnored() {
        var authorities = KeycloakAuthorityMapper.map(
                java.util.Arrays.asList("", "  ", "/", "///", null),
                Map.of("roles", java.util.Arrays.asList("", null, 42, "  "))
        );

        assertTrue(authorities.isEmpty());
    }

    @Test
    void missingClaimsYieldNoAuthorities() {
        assertTrue(KeycloakAuthorityMapper.map(null, null).isEmpty());
        assertTrue(KeycloakAuthorityMapper.fromClaims(Map.of()).isEmpty());
        assertTrue(KeycloakAuthorityMapper.map(List.of(), Map.of("roles", "not-a-list")).isEmpty());
    }

    @Test
    void claimsMapAndJwtConverterAgree() {
        Map<String, Object> claims = Map.of(
                "sub", "abc",
                "groups", List.of("/BMS"),
                "realm_access", Map.of("roles", List.of("admin"))
        );

        Jwt jwt = new Jwt("token", Instant.now(), Instant.now().plusSeconds(60), Map.of("alg", "none"), claims);

        assertEquals(
                Set.of("GROUP_BMS", "ROLE_ADMIN"),
                names(KeycloakAuthorityMapper.fromClaims(claims))
        );
        assertEquals(
                names(KeycloakAuthorityMapper.fromClaims(claims)),
                new KeycloakRoleMapper().convert(jwt).stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet())
        );
    }

    @Test
    void groupNamesAreRecoveredFromAuthoritiesWithoutPrefix() {
        var authorities = KeycloakAuthorityMapper.map(List.of("/BMS", "/PRISM"), Map.of("roles", List.of("admin")));

        assertEquals(Set.of("BMS", "PRISM"), KeycloakAuthorityMapper.groupNames(authorities));
    }

    @Test
    void normalizationIsCaseInsensitiveSoOrganizationChecksDoNotDependOnKeycloakCasing() {
        assertEquals(
                KeycloakAuthorityMapper.normalizeGroup("/bms"),
                KeycloakAuthorityMapper.normalizeGroup("BMS")
        );
    }
}
