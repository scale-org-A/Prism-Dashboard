package com.bms.processing.service;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.core.authority.AuthorityUtils;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({UserDirectoryService.class, AccessPolicy.class, UserDirectoryServiceTest.Config.class})
class UserDirectoryServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired UserDirectoryService directory;
    @Autowired AppUserRepository repository;
    @Autowired MutableClock clock;

    @AfterEach
    void tearDown() {
        repository.deleteAll();
        SecurityContextHolder.clearContext();
    }

    private static OAuth2AuthenticationToken oidcLogin(String subject, String username, String name, String email, String... authorities) {
        OidcIdToken token = OidcIdToken.withTokenValue("synthetic-token")
                .subject(subject)
                .claim("preferred_username", username)
                .claim("name", name)
                .claim("email", email)
                .issuedAt(Instant.parse("2026-10-01T11:59:00Z"))
                .expiresAt(Instant.parse("2026-10-01T12:59:00Z"))
                .build();

        List<SimpleGrantedAuthority> granted = java.util.Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList();

        return new OAuth2AuthenticationToken(new DefaultOidcUser(granted, token, "preferred_username"), granted, "keycloak");
    }

    @Test
    void aLoginIsRecordedByTheStableSubjectWithRolesAndGroupsButNoTokens() {
        Instant now = clock.instant();
        directory.record(oidcLogin("sub-1", "jane.doe", "Jane Doe", "jane@example.test", "ROLE_USER", "ROLE_ADMIN", "GROUP_BMS"));

        AppUserEntity user = repository.findBySubject("sub-1").orElseThrow();

        assertEquals("jane.doe", user.getUsername());
        assertEquals("Jane Doe", user.getDisplayName());
        assertEquals("jane@example.test", user.getEmail());
        assertEquals(java.util.Set.of("ADMIN", "USER"), user.roles());
        assertEquals(java.util.Set.of("BMS"), user.groups());
        assertEquals(now, user.getFirstSeenAt());
    }

    @Test
    void renamingAnAccountUpdatesTheSameRowRatherThanCreatingAnother() {
        directory.record(oidcLogin("sub-1", "jane.doe", "Jane Doe", "jane@example.test", "ROLE_USER"));
        clock.advance(Duration.ofHours(1));
        directory.record(oidcLogin("sub-1", "jane.smith", "Jane Smith", "jane@example.test", "ROLE_USER"));

        assertEquals(1, repository.count());
        assertEquals("jane.smith", repository.findBySubject("sub-1").orElseThrow().getUsername());
    }

    @Test
    void anActiveSessionDoesNotWriteOnEveryPageLoadButARoleChangeIsPickedUpAtOnce() {
        directory.record(oidcLogin("sub-1", "jane", "Jane", "j@example.test", "ROLE_USER"));
        Instant first = repository.findBySubject("sub-1").orElseThrow().getLastLoginAt();

        clock.advance(Duration.ofMinutes(2));
        directory.record(oidcLogin("sub-1", "jane", "Jane", "j@example.test", "ROLE_USER"));
        assertEquals(first, repository.findBySubject("sub-1").orElseThrow().getLastLoginAt(), "within the refresh window: no write");

        directory.record(oidcLogin("sub-1", "jane", "Jane", "j@example.test", "ROLE_USER", "ROLE_SYSTEM_ADMIN"));
        AppUserEntity changed = repository.findBySubject("sub-1").orElseThrow();
        assertTrue(changed.hasRole("system_admin"), "a changed role set is recorded immediately");

        clock.advance(Duration.ofMinutes(11));
        directory.record(oidcLogin("sub-1", "jane", "Jane", "j@example.test", "ROLE_USER", "ROLE_SYSTEM_ADMIN"));
        assertTrue(repository.findBySubject("sub-1").orElseThrow().getLastLoginAt().isAfter(first));
    }

    @Test
    void anonymousAndMissingAuthenticationsAreNeverRecorded() {
        assertTrue(directory.record(null).isEmpty());
        assertTrue(directory.record(new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))).isEmpty());
        assertEquals(0, repository.count());
    }

    @Test
    void aNonOidcLoginFallsBackToTheAuthenticationName() {
        directory.record(new TestingAuthenticationToken("e2e-user", "n/a", "ROLE_USER"));

        assertEquals("e2e-user", repository.findBySubject("e2e-user").orElseThrow().getUsername());
    }

    @Test
    void recordingFailuresNeverBlockTheCaller() {
        SecurityContextHolder.getContext().setAuthentication(
                new TestingAuthenticationToken("x".repeat(150), "n/a", "ROLE_USER"));

        directory.recordCurrentUser(); // over-long subject is ignored rather than throwing

        assertEquals(0, repository.count());
    }

    // ------------------------------------------------------------ reading is protected

    @Test
    @WithMockUser(roles = "VIEWER")
    void viewersMayListUsersForDisplay() {
        directory.record(new TestingAuthenticationToken("a", "n/a", "ROLE_USER"));
        directory.record(new TestingAuthenticationToken("b", "n/a", "ROLE_USER"));

        assertEquals(2, directory.findActive().size());
        assertFalse(directory.search("a").isEmpty());
    }

    @Test
    @WithMockUser(roles = "NOBODY")
    void accountsWithoutAnApplicationRoleCannotListUsers() {
        assertThrows(AccessDeniedException.class, () -> directory.findActive());
        assertThrows(AccessDeniedException.class, () -> directory.search("a"));
        assertThrows(AccessDeniedException.class, () -> directory.findBySubject("a"));
    }
}
