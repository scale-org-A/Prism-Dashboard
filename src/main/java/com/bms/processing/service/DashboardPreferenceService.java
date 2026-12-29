package com.bms.processing.service;

import com.bms.processing.entity.UserDashboardPreferenceEntity;
import com.bms.processing.model.DashboardPreferences;
import com.bms.processing.repository.UserDashboardPreferenceRepository;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Optional;

/**
 * Stores each user's dashboard settings in PostgreSQL, keyed by the stable Keycloak subject id.
 *
 * <ul>
 *   <li>Only the signed-in user's own settings can be read or changed: the key is derived from the
 *       security context here, never accepted from callers.</li>
 *   <li>Stored data is untrusted-on-read: it is parsed leniently and sanitized, and any corruption falls
 *       back to defaults instead of breaking the page.</li>
 *   <li>A save that changes nothing performs no write.</li>
 *   <li>Settings are presentation only and cannot grant or widen access.</li>
 *   <li>A session without a Keycloak subject (no stable identity) always gets defaults and cannot save.</li>
 * </ul>
 */
@Service
public class DashboardPreferenceService {

    private static final Logger log = LoggerFactory.getLogger(DashboardPreferenceService.class);

    private static final ObjectMapper MAPPER = new ObjectMapper()
            .configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
            .configure(DeserializationFeature.READ_UNKNOWN_ENUM_VALUES_AS_NULL, true);

    private final UserDashboardPreferenceRepository repository;
    private final CurrentUserService currentUserService;
    private final TransactionTemplate transactions;
    private final Clock clock;

    public DashboardPreferenceService(
            UserDashboardPreferenceRepository repository,
            CurrentUserService currentUserService,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.repository = repository;
        this.currentUserService = currentUserService;
        this.transactions = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    /** True when the current session has a stable identity, i.e. settings can be saved. */
    public boolean canPersist() {
        return currentUserService.getUserId().isPresent();
    }

    @PreAuthorize("isAuthenticated()")
    public DashboardPreferences loadForCurrentUser() {
        Optional<String> userId = currentUserService.getUserId();

        if (userId.isEmpty()) {
            return DashboardPreferences.defaults();
        }

        return repository.findByKeycloakUserId(userId.get())
                .map(this::parse)
                .orElseGet(DashboardPreferences::defaults);
    }

    /**
     * @return true if something was written; false if the settings were already identical
     */
    @PreAuthorize("isAuthenticated()")
    public boolean saveForCurrentUser(DashboardPreferences preferences) {
        String userId = currentUserService.getUserId()
                .orElseThrow(() -> new IllegalStateException(
                        "Settings cannot be saved because this session has no stable user identity."));

        DashboardPreferences clean = (preferences == null ? DashboardPreferences.defaults() : preferences).sanitized();

        try {
            return transactions.execute(status -> upsert(userId, clean));
        } catch (DataIntegrityViolationException raced) {
            // Two first saves for the same user raced on the unique key; the row exists now.
            return transactions.execute(status -> upsert(userId, clean));
        }
    }

    /** Deletes the stored settings so the user is back on the defaults. */
    @PreAuthorize("isAuthenticated()")
    public void resetForCurrentUser() {
        currentUserService.getUserId().ifPresent(userId ->
                transactions.executeWithoutResult(status -> repository.deleteByKeycloakUserId(userId)));
    }

    private boolean upsert(String userId, DashboardPreferences clean) {
        Optional<UserDashboardPreferenceEntity> existing = repository.findByKeycloakUserId(userId);

        if (existing.isPresent() && parse(existing.get()).sameAs(clean)) {
            return false;
        }

        LocalDateTime now = LocalDateTime.now(clock);
        UserDashboardPreferenceEntity entity = existing.orElseGet(UserDashboardPreferenceEntity::new);

        if (entity.getId() == null) {
            entity.setKeycloakUserId(userId);
            entity.setCreatedAt(now);
        }

        entity.setSchemaVersion(DashboardPreferences.CURRENT_VERSION);
        entity.setPreferences(write(clean));
        entity.setUpdatedAt(now);

        repository.saveAndFlush(entity);

        return true;
    }

    private DashboardPreferences parse(UserDashboardPreferenceEntity entity) {
        try {
            DashboardPreferences parsed = MAPPER.readValue(entity.getPreferences(), DashboardPreferences.class);
            return parsed == null ? DashboardPreferences.defaults() : parsed.sanitized();
        } catch (JsonProcessingException | RuntimeException ex) {
            // Never include the stored text in logs.
            log.warn("Stored dashboard preferences could not be read; using defaults ({})", ex.getClass().getSimpleName());
            return DashboardPreferences.defaults();
        }
    }

    private String write(DashboardPreferences preferences) {
        try {
            return MAPPER.writeValueAsString(preferences);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Dashboard preferences could not be serialized.", ex);
        }
    }
}
