package com.bms.processing.service.notification;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.SlaStage;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.SlaPolicyRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.lifecycle.LifecycleTestConfig;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.sla.SlaDashboardService.Dashboard;
import com.bms.processing.service.sla.SlaDashboardService.InFlightItem;
import com.bms.processing.service.sla.SlaEvaluator.Evaluation;
import com.bms.processing.service.sla.SlaEvaluator.State;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** The two periodic notification jobs: SLA breaches and expiring secure shares. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LifecycleTestConfig.class, SlaNotificationJob.class, ShareExpiryJob.class, NotificationPublisher.class, EmailOutboxService.class,
        NotificationBroadcaster.class, JobRunRecorder.class, ScheduledNotificationJobsTest.Config.class})
class ScheduledNotificationJobsTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired SlaNotificationJob slaJob;
    @Autowired ShareExpiryJob shareJob;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseSecureShareRepository shares;
    @Autowired SlaPolicyRepository policies;
    @Autowired AppUserRepository users;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean SlaDashboardService dashboard;
    @MockitoBean com.bms.processing.service.sla.CaseTurnaroundService turnaroundForLifecycle;

    CaseRecordEntity caseRecord;
    SlaPolicyEntity policy;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        user(users, "admin1", "ADMIN,USER", "PRISM", "admin1@example.test");
        user(users, "creator", "USER", "", "creator@example.test");
        caseRecord = cases.save(SyntheticData.adultCase("sla"));

        policy = new SlaPolicyEntity();
        policy.setName("Processing 10h");
        policy.setStage(SlaStage.PROCESSING);
        policy.setTargetMinutes(600);
        policy.setEnabled(true);
        policy = policies.save(policy);
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from case_secure_share");
        jdbc.update("delete from sla_policy");
        jdbc.update("delete from case_record");
        jdbc.update("delete from app_user_directory");
        Mockito.reset(dashboard);
    }

    private void overdue(Instant deadline) {
        Evaluation evaluation = new Evaluation(State.OVERDUE, Duration.ofHours(12), Duration.ofHours(10), deadline, 120, null);
        InFlightItem item = new InFlightItem(caseRecord, SlaStage.PROCESSING, null, policy, evaluation);

        when(dashboard.build(any())).thenReturn(new Dashboard(T0, 1, List.of(item), List.of(), 0, 0, List.of(), List.of(), List.of(), 0, false));
    }

    // ------------------------------------------------------------ SLA

    @Test
    void anOverdueCaseIsReportedOnceNoMatterHowOftenTheJobRuns() {
        overdue(T0.minus(Duration.ofHours(2)));

        assertEquals(1, slaJob.runOnce());
        assertEquals(0, slaJob.runOnce());
        assertEquals(0, slaJob.runOnce());

        var n = notifications.findAll().get(0);
        assertEquals(NotificationCategory.SLA_EXCEEDED, n.getCategory());
        assertEquals(caseRecord.getId(), n.getCaseRecordId());
        assertTrue(userNotifications.findByNotificationId(n.getId()).stream().anyMatch(r -> r.getRecipientUserId().equals("admin1")));
    }

    @Test
    void whenTheCaseEntersTheStageAgainTheNewDeadlineIsReportedAgain() {
        overdue(T0.minus(Duration.ofHours(2)));
        slaJob.runOnce();

        overdue(T0.plus(Duration.ofDays(3)));

        assertEquals(1, slaJob.runOnce());
        assertEquals(2, notifications.count());
    }

    @Test
    void anEmptyDashboardCreatesNothing() {
        when(dashboard.build(any())).thenReturn(new Dashboard(T0, 0, List.of(), List.of(), 0, 0, List.of(), List.of(), List.of(), 0, false));

        assertEquals(0, slaJob.runOnce());
    }

    // ------------------------------------------------------------ share expiry

    private CaseSecureShareEntity share(String token, LocalDateTime expiresAt, String createdBy, LocalDateTime revokedAt) {
        CaseSecureShareEntity s = new CaseSecureShareEntity();
        s.setCaseRecord(caseRecord);
        s.setRecipientName("Recipient");
        s.setRecipientEmail("recipient@example.test");
        s.setTokenHash(token);
        s.setAllowView(true);
        s.setAllowDownload(false);
        s.setExpiresAt(expiresAt);
        s.setCreatedBy(createdBy);
        s.setCreatedAt(LocalDateTime.ofInstant(T0, ZoneOffset.UTC).minusDays(5));
        s.setRevokedAt(revokedAt);
        s.setDownloadCount(0);
        s.setAccessCodeAttempts(0);

        return shares.save(s);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    @Test
    void theCreatorOfAShareThatExpiresSoonIsToldExactlyOnce() {
        share("t1", now().plusHours(20), "creator", null);

        assertEquals(1, shareJob.runOnce());
        assertEquals(0, shareJob.runOnce());

        var n = notifications.findAll().get(0);
        assertEquals(NotificationCategory.SECURE_SHARE_EXPIRING, n.getCategory());
        assertEquals(List.of("creator"), userNotifications.findByNotificationId(n.getId()).stream().map(r -> r.getRecipientUserId()).toList());
        assertTrue(!(n.getTitle() + n.getBody()).contains("example.test"), "the recipient address is not repeated in the notification");
    }

    @Test
    void sharesThatAreFarFromExpiryAlreadyExpiredRevokedOrOwnedByAnUnknownPersonAreIgnored() {
        share("far", now().plusDays(6), "creator", null);
        share("gone", now().minusHours(1), "creator", null);
        share("revoked", now().plusHours(5), "creator", now().minusHours(1));
        share("orphan", now().plusHours(5), "nobody-known", null);

        assertEquals(0, shareJob.runOnce());
        assertEquals(0, notifications.count());
    }

    @Test
    void extendingAShareLetsTheNextExpiryWarningThrough() {
        CaseSecureShareEntity s = share("ext", now().plusHours(20), "creator", null);
        assertEquals(1, shareJob.runOnce());

        s.setExpiresAt(now().plusHours(30));
        shares.save(s);

        assertEquals(1, shareJob.runOnce());
        assertEquals(2, notifications.count());
    }
}
