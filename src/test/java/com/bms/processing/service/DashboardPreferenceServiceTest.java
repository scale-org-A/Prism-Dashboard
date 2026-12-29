package com.bms.processing.service;

import com.bms.processing.entity.UserDashboardPreferenceEntity;
import com.bms.processing.model.DashboardPreferences;
import com.bms.processing.model.DashboardPreferences.LowerLayout;
import com.bms.processing.model.DashboardPreferences.Widget;
import com.bms.processing.repository.UserDashboardPreferenceRepository;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.when;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({DashboardPreferenceService.class, DashboardPreferenceServiceTest.Config.class})
@WithMockUser(username = "alice")
class DashboardPreferenceServiceTest {

    @TestConfiguration
    @EnableMethodSecurity
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));
        }
    }

    @Autowired DashboardPreferenceService service;
    @Autowired UserDashboardPreferenceRepository repository;
    @Autowired MutableClock clock;

    @MockitoBean CurrentUserService currentUser;

    private static final DashboardPreferences CUSTOM = new DashboardPreferences(
            1,
            LowerLayout.TWO_COLUMN,
            List.of(Widget.COMPLETED, Widget.PROCESSED, Widget.UPCOMING, Widget.ERRORS),
            Set.of(Widget.RECENT_ACTIVITY, Widget.PROCESSED)
    );

    @AfterEach
    void cleanUp() {
        repository.deleteAll();
    }

    private void signedInAs(String subject) {
        when(currentUser.getUserId()).thenReturn(Optional.of(subject));
    }

    @Test
    void newUsersGetTheDefaultsAndNothingIsWrittenOnLoad() {
        signedInAs("kc-sub-1");

        DashboardPreferences loaded = service.loadForCurrentUser();

        assertTrue(loaded.sameAs(DashboardPreferences.defaults()));
        assertEquals(0, repository.count(), "reading must not create rows");
    }

    @Test
    void savedPreferencesComeBackExactlyForTheSameUser() {
        signedInAs("kc-sub-1");

        assertTrue(service.saveForCurrentUser(CUSTOM));

        DashboardPreferences loaded = service.loadForCurrentUser();
        assertEquals(LowerLayout.TWO_COLUMN, loaded.lowerLayout());
        assertEquals(CUSTOM.lowerOrder(), loaded.lowerOrder());
        assertEquals(CUSTOM.hidden(), loaded.hidden());
    }

    @Test
    void preferencesFollowTheUserToAnotherBrowserOrWorkstation() {
        signedInAs("kc-sub-1");
        service.saveForCurrentUser(CUSTOM);

        // A different session of the same Keycloak user: same subject id, different everything else.
        // (Simulated by loading through a fresh read with no shared state.)
        repository.flush();
        DashboardPreferences fromOtherSession = service.loadForCurrentUser();

        assertTrue(fromOtherSession.sameAs(CUSTOM));
    }

    @Test
    void usersAreIsolatedFromEachOther() {
        signedInAs("kc-sub-1");
        service.saveForCurrentUser(CUSTOM);

        signedInAs("kc-sub-2");
        assertTrue(service.loadForCurrentUser().sameAs(DashboardPreferences.defaults()));

        service.saveForCurrentUser(DashboardPreferences.defaults().sanitized());
        signedInAs("kc-sub-1");
        assertTrue(service.loadForCurrentUser().sameAs(CUSTOM), "another user's save must not touch mine");
    }

    @Test
    void theKeyIsTheStableSubjectNotTheLoginName() {
        // The mock security user is named "alice" in both cases; only the subject differs.
        signedInAs("kc-sub-1");
        service.saveForCurrentUser(CUSTOM);

        signedInAs("kc-sub-9");
        assertTrue(service.loadForCurrentUser().sameAs(DashboardPreferences.defaults()));

        assertEquals(List.of("kc-sub-1"),
                repository.findAll().stream().map(UserDashboardPreferenceEntity::getKeycloakUserId).toList());
    }

    @Test
    void savingIdenticalPreferencesDoesNotWriteAgain() {
        signedInAs("kc-sub-1");
        service.saveForCurrentUser(CUSTOM);
        var firstUpdate = repository.findAll().get(0).getUpdatedAt();

        clock.advance(Duration.ofHours(1));

        assertFalse(service.saveForCurrentUser(CUSTOM), "no change means no write");
        assertEquals(firstUpdate, repository.findAll().get(0).getUpdatedAt());

        clock.advance(Duration.ofHours(1));
        assertTrue(service.saveForCurrentUser(DashboardPreferences.defaults()));
        assertTrue(repository.findAll().get(0).getUpdatedAt().isAfter(firstUpdate));
        assertEquals(1, repository.count(), "updates modify the existing row");
    }

    @Test
    void resetReturnsToDefaultsAndRemovesTheRow() {
        signedInAs("kc-sub-1");
        service.saveForCurrentUser(CUSTOM);

        service.resetForCurrentUser();

        assertEquals(0, repository.count());
        assertTrue(service.loadForCurrentUser().sameAs(DashboardPreferences.defaults()));
    }

    @Test
    void corruptOrHostileStoredDataFallsBackToDefaultsInsteadOfBreakingThePage() {
        signedInAs("kc-sub-1");

        UserDashboardPreferenceEntity row = new UserDashboardPreferenceEntity();
        row.setKeycloakUserId("kc-sub-1");
        row.setSchemaVersion(1);
        row.setPreferences("{not json at all");
        row.setCreatedAt(java.time.LocalDateTime.now());
        row.setUpdatedAt(java.time.LocalDateTime.now());
        repository.save(row);

        assertTrue(service.loadForCurrentUser().sameAs(DashboardPreferences.defaults()));
    }

    @Test
    void unknownWidgetsDuplicatesAndMissingEntriesAreRepairedOnRead() {
        signedInAs("kc-sub-1");

        UserDashboardPreferenceEntity row = new UserDashboardPreferenceEntity();
        row.setKeycloakUserId("kc-sub-1");
        row.setSchemaVersion(1);
        row.setPreferences("{\"version\":99,\"lowerLayout\":\"HOLOGRAM\",\"lowerOrder\":[\"ERRORS\",\"ERRORS\",\"NEEDS_ATTENTION\",\"NOPE\"],\"hidden\":[\"PROCESSED\",\"NOPE\"],\"extra\":true}");
        row.setCreatedAt(java.time.LocalDateTime.now());
        row.setUpdatedAt(java.time.LocalDateTime.now());
        repository.save(row);

        DashboardPreferences loaded = service.loadForCurrentUser();

        assertEquals(LowerLayout.STACKED, loaded.lowerLayout());
        assertEquals(List.of(Widget.ERRORS, Widget.UPCOMING, Widget.PROCESSED, Widget.COMPLETED), loaded.lowerOrder());
        assertEquals(Set.of(Widget.PROCESSED), loaded.hidden());
    }

    @Test
    void sessionsWithoutAStableIdentityGetDefaultsAndCannotSave() {
        when(currentUser.getUserId()).thenReturn(Optional.empty());

        assertFalse(service.canPersist());
        assertTrue(service.loadForCurrentUser().sameAs(DashboardPreferences.defaults()));
        assertThrows(IllegalStateException.class, () -> service.saveForCurrentUser(CUSTOM));
        assertEquals(0, repository.count());
    }

    @Test
    void simultaneousFirstSavesForOneUserEndWithExactlyOneRow() throws Exception {
        signedInAs("kc-sub-race");

        ExecutorService pool = Executors.newFixedThreadPool(6);
        try {
            var context = org.springframework.security.core.context.SecurityContextHolder.getContext();
            List<Future<Boolean>> results = new ArrayList<>();

            for (int i = 0; i < 6; i++) {
                Callable<Boolean> task = () -> {
                    org.springframework.security.core.context.SecurityContextHolder.setContext(context);
                    return service.saveForCurrentUser(CUSTOM);
                };
                results.add(pool.submit(task));
            }

            for (Future<Boolean> result : results) {
                result.get(); // none may throw
            }
        } finally {
            pool.shutdownNow();
        }

        assertEquals(1, repository.count());
        assertTrue(service.loadForCurrentUser().sameAs(CUSTOM));
    }

    @Test
    @org.springframework.security.test.context.support.WithAnonymousUser
    void unauthenticatedCallersCannotReadOrChangeSettings() {
        signedInAs("kc-sub-1");

        assertThrows(AccessDeniedException.class, () -> service.loadForCurrentUser());
        assertThrows(AccessDeniedException.class, () -> service.saveForCurrentUser(CUSTOM));
        assertThrows(AccessDeniedException.class, () -> service.resetForCurrentUser());
    }

    // ------------------------------------------------------------ the Operational Queues widget was removed from Summary

    @Test
    void theSummaryHasExactlyTheOriginalWidgetsAndNoQueuesWidget() {
        assertEquals(List.of("NEEDS_ATTENTION", "PROCESSING", "RECENT_ACTIVITY", "UPCOMING", "ERRORS", "PROCESSED", "COMPLETED"),
                java.util.Arrays.stream(Widget.values()).map(Enum::name).toList());
        assertTrue(java.util.Arrays.stream(Widget.values()).noneMatch(w -> w.label().contains("Queues")));
        assertEquals(List.of(Widget.UPCOMING, Widget.ERRORS, Widget.PROCESSED, Widget.COMPLETED), DashboardPreferences.defaultLowerOrder());
    }

    /** What the database holds for someone who saved their layout while the widget existed. */
    private void storeLayout(String subject, String json) {
        UserDashboardPreferenceEntity row = new UserDashboardPreferenceEntity();
        row.setKeycloakUserId(subject);
        row.setSchemaVersion(1);
        row.setPreferences(json);
        row.setCreatedAt(java.time.LocalDateTime.now());
        row.setUpdatedAt(java.time.LocalDateTime.now());
        repository.save(row);
    }

    @Test
    void aLayoutSavedWhileTheQueuesWidgetExistedLoadsSafelyAndKeepsTheRestOfTheChoices() {
        signedInAs("kc-sub-1");
        storeLayout("kc-sub-1", "{\"version\":1,\"lowerLayout\":\"TWO_COLUMN\",\"lowerOrder\":[\"COMPLETED\",\"QUEUES\",\"ERRORS\"],"
                + "\"hidden\":[\"QUEUES\",\"RECENT_ACTIVITY\",\"PROCESSED\"]}");

        DashboardPreferences loaded = service.loadForCurrentUser();

        assertEquals(LowerLayout.TWO_COLUMN, loaded.lowerLayout(), "the two-column choice survives");
        assertEquals(List.of(Widget.COMPLETED, Widget.ERRORS, Widget.UPCOMING, Widget.PROCESSED), loaded.lowerOrder(), "the order survives");
        assertEquals(Set.of(Widget.RECENT_ACTIVITY, Widget.PROCESSED), loaded.hidden(), "what they hid stays hidden; the removed widget is dropped");
        assertTrue(loaded.isVisible(Widget.NEEDS_ATTENTION));
    }

    @Test
    void aLayoutThatOnlyHidTheQueuesWidgetLoadsAsEverythingVisible() {
        signedInAs("kc-sub-1");
        storeLayout("kc-sub-1", "{\"version\":1,\"lowerLayout\":\"STACKED\",\"lowerOrder\":[\"UPCOMING\",\"ERRORS\",\"PROCESSED\",\"COMPLETED\"],\"hidden\":[\"QUEUES\"]}");

        assertTrue(service.loadForCurrentUser().hidden().isEmpty());
        assertTrue(service.loadForCurrentUser().sameAs(DashboardPreferences.defaults()));
    }

    @Test
    void savingAfterLoadingAnOldLayoutWritesNothingAboutTheRemovedWidget() {
        signedInAs("kc-sub-1");
        storeLayout("kc-sub-1", "{\"version\":1,\"lowerLayout\":\"STACKED\",\"lowerOrder\":[\"QUEUES\",\"ERRORS\"],\"hidden\":[\"QUEUES\",\"ERRORS\"]}");

        DashboardPreferences loaded = service.loadForCurrentUser();
        service.saveForCurrentUser(new DashboardPreferences(1, LowerLayout.TWO_COLUMN, loaded.lowerOrder(), Set.of(Widget.UPCOMING)));

        String stored = repository.findByKeycloakUserId("kc-sub-1").orElseThrow().getPreferences();

        assertFalse(stored.contains("QUEUES"), stored);
        assertEquals(Set.of(Widget.UPCOMING), service.loadForCurrentUser().hidden());
    }

    @Test
    void sanitizingNeverLetsATopWidgetIntoTheLowerOrder() {
        var prefs = new DashboardPreferences(1, null,
                List.of(Widget.NEEDS_ATTENTION, Widget.RECENT_ACTIVITY, Widget.COMPLETED), null).sanitized();

        assertEquals(List.of(Widget.COMPLETED, Widget.UPCOMING, Widget.ERRORS, Widget.PROCESSED), prefs.lowerOrder());
        assertEquals(LowerLayout.STACKED, prefs.lowerLayout());
        assertTrue(prefs.hidden().isEmpty());
    }
}
