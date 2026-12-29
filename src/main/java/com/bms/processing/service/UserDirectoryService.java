package com.bms.processing.service;

import com.bms.processing.config.KeycloakAuthorityMapper;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.repository.AppUserRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.event.InteractiveAuthenticationSuccessEvent;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.TreeSet;

/**
 * Remembers who has signed in. Used to offer real users as task assignees and notification recipients and to
 * check that an assignee exists. See {@link AppUserEntity} for why this is a cache, not an authority.
 */
@Service
public class UserDirectoryService {

    private static final Logger log = LoggerFactory.getLogger(UserDirectoryService.class);

    /** A session that is still active refreshes its row at most this often. */
    static final Duration REFRESH_INTERVAL = Duration.ofMinutes(10);

    private final AppUserRepository repository;
    private final Clock clock;

    public UserDirectoryService(AppUserRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @EventListener
    public void onLogin(InteractiveAuthenticationSuccessEvent event) {
        try {
            record(event.getAuthentication());
        } catch (RuntimeException ex) {
            // Never block a login because the directory could not be written.
            log.warn("User directory update failed: {}", ex.getClass().getSimpleName());
        }
    }

    /** Records the signed-in user if the row is missing or stale. Safe to call on every page load. */
    public void recordCurrentUser() {
        try {
            record(SecurityContextHolder.getContext().getAuthentication());
        } catch (RuntimeException ex) {
            log.warn("User directory update failed: {}", ex.getClass().getSimpleName());
        }
    }

    @Transactional
    public Optional<AppUserEntity> record(Authentication authentication) {
        if (authentication == null
                || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken) {
            return Optional.empty();
        }

        String subject = subjectOf(authentication);

        if (subject == null || subject.isBlank() || subject.length() > 100) {
            return Optional.empty();
        }

        String roles = names(authentication.getAuthorities(), KeycloakAuthorityMapper.ROLE_PREFIX);
        String groups = names(authentication.getAuthorities(), KeycloakAuthorityMapper.GROUP_PREFIX);
        Instant now = clock.instant();

        AppUserEntity user = repository.findBySubject(subject).orElse(null);

        if (user == null) {
            user = new AppUserEntity();
            user.setSubject(subject);
            user.setFirstSeenAt(now);
        } else if (user.getLastLoginAt() != null
                && Duration.between(user.getLastLoginAt(), now).compareTo(REFRESH_INTERVAL) < 0
                && roles.equals(user.getRoleNames())
                && groups.equals(user.getGroupNames())) {
            return Optional.of(user);
        }

        user.setUsername(authentication.getName());
        user.setLastLoginAt(now);
        user.setRoleNames(roles);
        user.setGroupNames(groups);
        user.setActive(true);

        if (authentication.getPrincipal() instanceof OidcUser oidc) {
            user.setDisplayName(trim(oidc.getFullName(), 255));
            user.setEmail(trim(oidc.getEmail(), 320));

            if (oidc.getPreferredUsername() != null) {
                user.setUsername(oidc.getPreferredUsername());
            }
        }

        return Optional.of(repository.save(user));
    }

    // ------------------------------------------------------------------ reading (for the UI)

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<AppUserEntity> findActive() {
        return repository.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<AppUserEntity> search(String query) {
        String q = query == null ? "" : query.trim();

        return q.isEmpty() ? findActive() : repository.search(q);
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public Optional<AppUserEntity> findBySubject(String subject) {
        return subject == null || subject.isBlank() ? Optional.empty() : repository.findBySubject(subject);
    }

    // ------------------------------------------------------------------ helpers

    static String subjectOf(Authentication authentication) {
        if (authentication.getPrincipal() instanceof OidcUser oidc && oidc.getSubject() != null) {
            return oidc.getSubject();
        }

        return authentication.getName();
    }

    private static String names(Collection<? extends GrantedAuthority> authorities, String prefix) {
        TreeSet<String> names = new TreeSet<>();

        for (GrantedAuthority authority : authorities) {
            String value = authority.getAuthority();

            if (value != null && value.startsWith(prefix) && value.length() > prefix.length()) {
                names.add(value.substring(prefix.length()).toUpperCase(Locale.ROOT));
            }
        }

        return String.join(",", names);
    }

    private static String trim(String value, int max) {
        if (value == null || value.isBlank()) {
            return null;
        }

        String trimmed = value.trim();

        return trimmed.length() > max ? trimmed.substring(0, max) : trimmed;
    }
}
