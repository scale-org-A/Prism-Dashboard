package com.bms.processing.service.notification;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.RouteTargetType;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RecipientResolverTest {

    private static AppUserEntity user(String subject, String roles, String groups, boolean active) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(subject);
        u.setUsername(subject);
        u.setRoleNames(roles);
        u.setGroupNames(groups);
        u.setActive(active);
        u.setFirstSeenAt(Instant.EPOCH);
        u.setLastLoginAt(Instant.EPOCH);
        return u;
    }

    private static final List<AppUserEntity> USERS = List.of(
            user("admin1", "ADMIN,USER", "PRISM", true),
            user("user1", "USER", "BMS", true),
            user("user2", "USER", "", true),
            user("viewer1", "VIEWER", "", true),
            user("sys1", "SYSTEM_ADMIN", "", true),
            user("gone", "ADMIN", "", false));

    private static NotificationRouteEntity route(NotificationCategory c, RouteTargetType t, String v, NotificationSeverity min, String site) {
        NotificationRouteEntity r = new NotificationRouteEntity();
        r.setCategory(c);
        r.setTargetType(t);
        r.setTargetValue(v);
        r.setMinSeverity(min);
        r.setSiteName(site);
        return r;
    }

    private static NotificationRequest request(NotificationCategory c, NotificationSeverity s) {
        return NotificationRequest.of(c, s, "k");
    }

    @Test
    void withoutConfiguredRoutesTheDefaultsApplyAndInactiveUsersAreNeverNotified() {
        Set<String> who = RecipientResolver.resolve(request(NotificationCategory.INCOMING_STUDY_REVIEW, NotificationSeverity.HIGH), List.of(), USERS);

        assertEquals(Set.of("admin1", "user1", "user2"), who, "ADMIN and USER roles; no viewers, no inactive accounts");
    }

    @Test
    void configuredRoutesReplaceTheDefaultsForThatCategoryOnly() {
        var routes = List.of(route(NotificationCategory.INCOMING_STUDY_REVIEW, RouteTargetType.GROUP, "BMS", NotificationSeverity.INFO, null));

        assertEquals(Set.of("user1"), RecipientResolver.resolve(request(NotificationCategory.INCOMING_STUDY_REVIEW, NotificationSeverity.HIGH), routes, USERS));
        assertEquals(Set.of("sys1"), RecipientResolver.resolve(request(NotificationCategory.SYSTEM_HEALTH, NotificationSeverity.HIGH), List.of(), USERS),
                "another category still uses its own defaults");
    }

    @Test
    void aRouteHasAMinimumSeverityAndCanBeLimitedToASite() {
        var routes = List.of(
                route(NotificationCategory.SLA_EXCEEDED, RouteTargetType.USER, "user2", NotificationSeverity.CRITICAL, null),
                route(NotificationCategory.SLA_EXCEEDED, RouteTargetType.USER, "user1", NotificationSeverity.INFO, "Main Site"));

        assertEquals(Set.of("user1"), RecipientResolver.resolve(
                request(NotificationCategory.SLA_EXCEEDED, NotificationSeverity.HIGH).withCase(1L, "main site", null), routes, USERS));
        assertEquals(Set.of("user2"), RecipientResolver.resolve(
                request(NotificationCategory.SLA_EXCEEDED, NotificationSeverity.CRITICAL).withCase(1L, "Elsewhere", null), routes, USERS));
        assertTrue(RecipientResolver.resolve(
                request(NotificationCategory.SLA_EXCEEDED, NotificationSeverity.INFO).withCase(1L, "Elsewhere", null), routes, USERS).isEmpty());
    }

    @Test
    void disabledRoutesDoNothing() {
        var disabled = route(NotificationCategory.SLA_EXCEEDED, RouteTargetType.USER, "user1", NotificationSeverity.INFO, null);
        disabled.setEnabled(false);

        assertTrue(RecipientResolver.resolve(request(NotificationCategory.SLA_EXCEEDED, NotificationSeverity.CRITICAL), List.of(disabled), USERS).isEmpty());
    }

    @Test
    void caseOwnersAndTaskAssigneesAreAddressedThroughTheirRoutesAndMustBeKnownUsers() {
        var req = request(NotificationCategory.THIRD_PARTY_FAILURE, NotificationSeverity.CRITICAL).withCase(5L, "x", "user2");
        assertTrue(RecipientResolver.resolve(req, List.of(), USERS).contains("user2"), "the case owner");

        var taskReq = request(NotificationCategory.TASK_OVERDUE, NotificationSeverity.HIGH).withTask(9L, "user1");
        assertEquals(Set.of("user1"), RecipientResolver.resolve(taskReq, List.of(), USERS));

        var ghost = request(NotificationCategory.TASK_OVERDUE, NotificationSeverity.HIGH).withTask(9L, "someone-unknown");
        assertTrue(RecipientResolver.resolve(ghost, List.of(), USERS).isEmpty(), "a recipient who is not a known user is dropped");
    }

    @Test
    void explicitRecipientsAlwaysCountButNeverTheActorAndNeverInactiveUsers() {
        var req = request(NotificationCategory.CASE_ASSIGNED, NotificationSeverity.INFO)
                .withRecipients(Set.of("user1", "gone", "admin1")).withActor("admin1");

        assertEquals(Set.of("user1"), RecipientResolver.resolve(req, List.of(), USERS));
    }
}
