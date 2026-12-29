package com.bms.processing.service.notification;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.DomainEvents.CaseIssueCreated;
import com.bms.processing.service.DomainEvents.CaseIssueResolved;
import com.bms.processing.service.DomainEvents.SecureShareDeliveryFailed;
import com.bms.processing.service.VendorStatusChangedEvent;
import com.bms.processing.service.discovery.IncomingStudyEvent;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Domain events become generic notifications, and only for work that actually committed. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({NotificationTriggers.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        NotificationTriggersTest.Config.class})
class NotificationTriggersTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired ApplicationEventPublisher events;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired AppUserRepository users;
    @Autowired JdbcTemplate jdbc;

    TransactionTemplate tx;

    @BeforeEach
    void setUp() {
        tx = new TransactionTemplate(transactionManager);
        user(users, "admin1", "ADMIN,USER", "PRISM", "admin1@example.test");
        user(users, "user1", "USER", "", "user1@example.test");
        user(users, "creator", "USER", "", "creator@example.test");
        user(users, "sys1", "SYSTEM_ADMIN", "", "sys1@example.test");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from app_user_directory");
    }

    private void inCommittedTransaction(Object event) {
        tx.executeWithoutResult(status -> events.publishEvent(event));
    }

    private void inRolledBackTransaction(Object event) {
        tx.executeWithoutResult(status -> {
            events.publishEvent(event);
            status.setRollbackOnly();
        });
    }

    private NotificationEntity only() {
        List<NotificationEntity> all = notifications.findAll();
        assertEquals(1, all.size());
        return all.get(0);
    }

    // ------------------------------------------------------------ incoming studies

    @Test
    void aStudyThatNeedsReviewTellsStaffOnceItsTransactionHasCommitted() {
        inCommittedTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.NEEDS_REVIEW));

        NotificationEntity n = only();
        assertEquals(NotificationCategory.INCOMING_STUDY_REVIEW, n.getCategory());
        assertEquals(NotificationSeverity.NORMAL, n.getSeverity());
        assertEquals(10L, n.getStudyId());
        assertEquals(List.of("admin1", "creator", "user1"),
                userNotifications.findByNotificationId(n.getId()).stream().map(r -> r.getRecipientUserId()).sorted().toList(),
                "staff (ADMIN and USER roles) are told, not system administrators");
    }

    @Test
    void aStudyEventFromARolledBackTransactionTellsNobody() {
        inRolledBackTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.NEEDS_REVIEW));

        assertEquals(0, notifications.count());
    }

    @Test
    void theSameStudyEventTwiceMakesOneNotificationButDifferentKindsAreSeparate() {
        inCommittedTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.NEEDS_REVIEW));
        inCommittedTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.NEEDS_REVIEW));
        assertEquals(1, notifications.count());

        inCommittedTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.INCOMPLETE_TRANSFER));
        assertEquals(2, notifications.count());
    }

    @Test
    void eachStudyKindMapsToItsOwnCategory() {
        inCommittedTransaction(new IncomingStudyEvent(1L, 1L, IncomingStudyEvent.Kind.UNMATCHED));
        inCommittedTransaction(new IncomingStudyEvent(2L, 1L, IncomingStudyEvent.Kind.DEMOGRAPHIC_MISMATCH));
        inCommittedTransaction(new IncomingStudyEvent(3L, 1L, IncomingStudyEvent.Kind.READY_TO_CONFIRM));

        List<NotificationCategory> categories = notifications.findAll().stream().map(NotificationEntity::getCategory).toList();

        assertEquals(2, categories.stream().filter(c -> c == NotificationCategory.INCOMING_STUDY_REVIEW).count());
        assertEquals(1, categories.stream().filter(c -> c == NotificationCategory.DEMOGRAPHIC_MISMATCH).count());
    }

    @Test
    void studyNotificationTextCarriesNoPatientData() {
        inCommittedTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.DEMOGRAPHIC_MISMATCH));

        NotificationEntity n = only();
        String text = (n.getTitle() + " " + n.getBody()).toLowerCase();

        assertFalse(text.contains("patient name") || text.contains("birth") || text.contains("mrn"));
    }

    // ------------------------------------------------------------ vendors and issues

    @Test
    void aVendorErrorIsHighAndOtherVendorChangesAreSilent() {
        inCommittedTransaction(new VendorStatusChangedEvent(5L, "IMEKA", "WAITING", "RECEIVED", T0));
        assertEquals(0, notifications.count());

        inCommittedTransaction(new VendorStatusChangedEvent(5L, "IMEKA", "WAITING", "ERROR", T0));

        NotificationEntity n = only();
        assertEquals(NotificationCategory.THIRD_PARTY_FAILURE, n.getCategory());
        assertEquals(NotificationSeverity.HIGH, n.getSeverity());
        assertEquals(5L, n.getCaseRecordId());
    }

    @Test
    void aVendorErrorIsAlsoReportedWhenNoTransactionIsActive() {
        events.publishEvent(new VendorStatusChangedEvent(5L, "DURAMAP", "WAITING", "ERROR", T0));

        assertEquals(1, notifications.count());
    }

    @Test
    void aVendorErrorFromARolledBackTransactionIsNotReported() {
        inRolledBackTransaction(new VendorStatusChangedEvent(5L, "IMEKA", "WAITING", "ERROR", T0));

        assertEquals(0, notifications.count());
    }

    @Test
    void onlyBlockingIssuesNotifyAndOnlyAfterCommit() {
        inCommittedTransaction(new CaseIssueCreated(1L, 7L, false, "someone"));
        inRolledBackTransaction(new CaseIssueCreated(2L, 7L, true, "someone"));
        assertEquals(0, notifications.count());

        inCommittedTransaction(new CaseIssueCreated(3L, 7L, true, "someone"));

        assertEquals(NotificationCategory.WORKFLOW_BLOCKER, only().getCategory());
    }

    @Test
    void resolvingABlockingIssueTellsTheAdministratorsOnceAndOtherIssuesAndRollbacksSayNothing() {
        inCommittedTransaction(new CaseIssueResolved(1L, 7L, false, "someone"));
        inRolledBackTransaction(new CaseIssueResolved(2L, 7L, true, "someone"));
        assertEquals(0, notifications.count(), "a non-blocking issue and a rolled-back change are silent");

        inCommittedTransaction(new CaseIssueResolved(3L, 7L, true, "someone"));
        inCommittedTransaction(new CaseIssueResolved(3L, 7L, true, "someone"));

        NotificationEntity n = only();

        assertEquals(NotificationCategory.WORKFLOW_UNBLOCKED, n.getCategory());
        assertEquals(NotificationSeverity.INFO, n.getSeverity());
        assertEquals(7L, n.getCaseRecordId());
        assertEquals("ISSUERESOLVED:3", n.getDedupeKey(), "one notice per resolved issue");
        assertFalse((n.getTitle() + " " + n.getBody()).contains("7"), "no ids in the text");
    }

    @Test
    void thePersonWhoResolvedTheIssueIsNotToldAboutIt() {
        user(users, "admin2", "ADMIN", "", "admin2@example.test");

        inCommittedTransaction(new CaseIssueResolved(4L, 7L, true, "admin1"));

        assertEquals(List.of("admin2"),
                userNotifications.findByNotificationId(only().getId()).stream().map(r -> r.getRecipientUserId()).sorted().toList(),
                "admin1 resolved it; the other administrator is told");
    }

    @Test
    void aStudyThatIsReadyForStaffIsDescribedAsAwaitingVerification() {
        inCommittedTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.READY_TO_CONFIRM));

        NotificationEntity n = only();

        assertEquals(NotificationCategory.INCOMING_STUDY_REVIEW, n.getCategory());
        assertEquals("An incoming study is awaiting verification", n.getTitle());
        assertTrue(n.getBody().contains("verify"), n.getBody());
        assertEquals(10L, n.getStudyId());
    }

    // ------------------------------------------------------------ secure share

    @Test
    void aShareDeliveryFailureReachesTheCreatorEvenThoughItsTransactionRollsBack() {
        inRolledBackTransaction(new SecureShareDeliveryFailed(3L, 9L, "creator"));

        NotificationEntity n = only();
        assertEquals(NotificationCategory.SECURE_SHARE_DELIVERY_FAILED, n.getCategory());
        assertEquals(NotificationSeverity.HIGH, n.getSeverity());
        assertEquals(List.of("creator"), userNotifications.findByNotificationId(n.getId()).stream().map(r -> r.getRecipientUserId()).toList());
    }

    @Test
    void aShareFailureForAnUnknownCreatorNotifiesNobodyRatherThanEveryone() {
        inRolledBackTransaction(new SecureShareDeliveryFailed(3L, 9L, "ghost"));

        assertEquals(0, notifications.count());
    }

    // ------------------------------------------------------------ protocol validation

    @Test
    void aProtocolFailureIsAnnouncedOnceForTheSameSeriesSetAndAgainForADifferentOne() {
        inCommittedTransaction(new com.bms.processing.service.protocol.ProtocolValidationFailed(5L, 10L, null, "Main", "abcdef0123456789abcdef"));
        inCommittedTransaction(new com.bms.processing.service.protocol.ProtocolValidationFailed(5L, 10L, null, "Main", "abcdef0123456789abcdef"));

        NotificationEntity n = only();
        assertEquals(NotificationCategory.PROTOCOL_VALIDATION_FAILED, n.getCategory());
        assertEquals(NotificationSeverity.HIGH, n.getSeverity());
        assertEquals(10L, n.getStudyId());
        assertEquals("Main", n.getSiteName());
        assertFalse((n.getTitle() + n.getBody()).toLowerCase().contains("patient name"));

        inCommittedTransaction(new com.bms.processing.service.protocol.ProtocolValidationFailed(5L, 10L, null, "Main", "99999999999999999999"));

        assertEquals(2, notifications.count());
    }

    @Test
    void aProtocolFailureFromARolledBackTransactionTellsNobody() {
        inRolledBackTransaction(new com.bms.processing.service.protocol.ProtocolValidationFailed(5L, 10L, null, "Main", "abc"));

        assertEquals(0, notifications.count());
    }

    @Test
    void anIssueRaisedByProtocolValidationDoesNotAlsoSendTheGenericBlockedNotice() {
        inCommittedTransaction(new CaseIssueCreated(1L, 7L, true, com.bms.processing.service.protocol.ProtocolValidationService.ACTOR));
        assertEquals(0, notifications.count());

        inCommittedTransaction(new CaseIssueCreated(2L, 7L, true, "nurse"));

        assertEquals(NotificationCategory.WORKFLOW_BLOCKER, only().getCategory(), "an issue a person raised still notifies");
    }

    // ------------------------------------------------------------ system health

    private static com.bms.processing.service.health.HealthStatusChanged health(
            com.bms.processing.model.HealthStatus status, com.bms.processing.model.HealthCriticality criticality, boolean recovered, long secondsIntoTheDay) {
        return new com.bms.processing.service.health.HealthStatusChanged(4L, "PostgreSQL database", status, criticality, recovered,
                "The database could not be reached.", T0.plusSeconds(secondsIntoTheDay));
    }

    @Test
    void aCriticalComponentThatIsDownIsCriticalAndGoesOnlyToSystemAdministrators() {
        inCommittedTransaction(health(com.bms.processing.model.HealthStatus.DOWN, com.bms.processing.model.HealthCriticality.CRITICAL, false, 0));

        NotificationEntity n = only();
        assertEquals(NotificationCategory.SYSTEM_HEALTH, n.getCategory());
        assertEquals(NotificationSeverity.CRITICAL, n.getSeverity());
        assertEquals("A system component is down", n.getTitle());
        assertTrue(n.getBody().contains("PostgreSQL database"));
        assertEquals(List.of("sys1"), userNotifications.findByNotificationId(n.getId()).stream().map(r -> r.getRecipientUserId()).toList(),
                "ADMIN and USER are not told about infrastructure");
    }

    @Test
    void otherProblemsAreWarningsAndARecoveryIsInformation() {
        inCommittedTransaction(health(com.bms.processing.model.HealthStatus.DOWN, com.bms.processing.model.HealthCriticality.IMPORTANT, false, 0));
        inCommittedTransaction(health(com.bms.processing.model.HealthStatus.DEGRADED, com.bms.processing.model.HealthCriticality.CRITICAL, false, 10));
        inCommittedTransaction(health(com.bms.processing.model.HealthStatus.HEALTHY, com.bms.processing.model.HealthCriticality.CRITICAL, true, 20));

        List<NotificationEntity> all = notifications.findAll().stream().sorted(java.util.Comparator.comparing(NotificationEntity::getCreatedAt).thenComparing(NotificationEntity::getId)).toList();

        assertEquals(3, all.size());
        assertEquals(List.of(NotificationSeverity.HIGH, NotificationSeverity.HIGH, NotificationSeverity.INFO),
                all.stream().map(NotificationEntity::getSeverity).toList());
        assertTrue(all.stream().anyMatch(n -> n.getTitle().equals("A system component is degraded")));
        assertTrue(all.stream().anyMatch(n -> n.getTitle().equals("A system component recovered")));
    }

    @Test
    void theSameHealthEventIsNotAnnouncedTwiceButANewIncidentIs() {
        var first = health(com.bms.processing.model.HealthStatus.DOWN, com.bms.processing.model.HealthCriticality.CRITICAL, false, 0);
        inCommittedTransaction(first);
        inCommittedTransaction(first);
        assertEquals(1, notifications.count());

        inCommittedTransaction(health(com.bms.processing.model.HealthStatus.DOWN, com.bms.processing.model.HealthCriticality.CRITICAL, false, 3600));

        assertEquals(2, notifications.count(), "an hour later is a different incident");
    }

    @Test
    void aHealthEventFromARolledBackTransactionTellsNobody() {
        inRolledBackTransaction(health(com.bms.processing.model.HealthStatus.DOWN, com.bms.processing.model.HealthCriticality.CRITICAL, false, 0));

        assertEquals(0, notifications.count());
    }

    @Test
    void aProblemInOneHandlerNeverBreaksTheCaller() {
        jdbc.update("delete from app_user_directory");

        inCommittedTransaction(new IncomingStudyEvent(10L, 1L, IncomingStudyEvent.Kind.NEEDS_REVIEW));

        assertEquals(0, notifications.count(), "nobody to tell: nothing stored, and no exception reached the publisher of the event");
    }
}
