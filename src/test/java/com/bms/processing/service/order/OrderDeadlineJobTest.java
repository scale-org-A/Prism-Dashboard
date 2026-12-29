package com.bms.processing.service.order;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.OrderType;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.lifecycle.LifecycleTestConfig;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The order deadline notifications. Times are Central (UTC-5 in October 2026): an order placed Monday 19 October at 10 AM is
 * due Tuesday 20 October at 6 PM, which is 23:00 UTC.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LifecycleTestConfig.class, OrderDeadlineJob.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class,
        JobRunRecorder.class, OrderDeadlineJobTest.Config.class})
class OrderDeadlineJobTest {

    @org.springframework.test.context.bean.override.mockito.MockitoBean com.bms.processing.service.sla.CaseTurnaroundService turnaroundForLifecycle;
    @org.springframework.test.context.bean.override.mockito.MockitoBean com.bms.processing.service.sla.SlaDashboardService dashboardForLifecycle;

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(Instant.parse("2026-10-20T12:00:00Z"));
        }
    }

    private static final Instant DUE = Instant.parse("2026-10-20T23:00:00Z"); // Tuesday 6 PM Central

    @Autowired OrderDeadlineJob job;
    @Autowired PatientOrderRepository orders;
    @Autowired CaseRecordRepository cases;
    @Autowired AppUserRepository users;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired JdbcTemplate jdbc;
    @Autowired MutableClock clock;

    private CaseRecordEntity patient;

    @BeforeEach
    void setUp() {
        clock.set(Instant.parse("2026-10-20T12:00:00Z"));
        patient = cases.save(SyntheticData.adultCase("DL1"));

        user("prism-lead", "ADMIN,USER", "PRISM");
        user("prism-one", "USER", "PRISM");
        user("prism-two", "USER", "PRISM");
        user("bms-one", "", "BMS");
        user("bms-admin", "ADMIN", "BMS");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from scheduled_job_run");
        jdbc.update("delete from patient_order");
        jdbc.update("delete from app_user_directory");
        jdbc.update("delete from case_record");
    }

    private void user(String subject, String roles, String groups) {
        AppUserEntity u = new AppUserEntity();

        u.setSubject(subject);
        u.setUsername(subject);
        u.setDisplayName(subject);
        u.setEmail(subject + "@example.test");
        u.setRoleNames(roles);
        u.setGroupNames(groups);
        u.setFirstSeenAt(Instant.parse("2026-10-01T00:00:00Z"));
        u.setLastLoginAt(Instant.parse("2026-10-01T00:00:00Z"));
        users.save(u);
    }

    private PatientOrderEntity order(OrderStatus status) {
        PatientOrderEntity o = new PatientOrderEntity();

        o.setCaseRecordId(patient.getId());
        o.setSiteName("Test Site");
        o.setOrderType(OrderType.LINKS);
        o.setStatus(status);
        o.setRequestedByUserId("bms-one");
        o.setRequestedByName("bms-one");
        o.setRequestedAt(Instant.parse("2026-10-19T15:00:00Z"));
        o.setEligibleAt(Instant.parse("2026-10-19T15:00:00Z"));
        o.setDueAt(DUE);

        return orders.save(o);
    }

    private List<NotificationEntity> sent(NotificationCategory category) {
        return notifications.findAll().stream().filter(n -> n.getCategory() == category).toList();
    }

    private List<String> recipients(NotificationEntity n) {
        return userNotifications.findByNotificationId(n.getId()).stream().map(r -> r.getRecipientUserId()).sorted().toList();
    }

    // ------------------------------------------------------------ nearing the deadline

    @Test
    void nothingIsSaidWhileTheDeadlineIsFarAway() {
        order(OrderStatus.REQUESTED);

        assertEquals(0, job.runOnce()); // Tuesday 7 AM Central, 11 hours before the deadline
        assertEquals(0, notifications.count());
    }

    @Test
    void thePrismTeamIsWarnedOnceInTheTwoHoursBeforeTheDeadline() {
        order(OrderStatus.IN_PROGRESS);
        clock.set(Instant.parse("2026-10-20T21:30:00Z")); // 4:30 PM, 90 minutes to go

        assertEquals(1, job.runOnce());
        assertEquals(0, job.runOnce(), "the same warning is not repeated");

        NotificationEntity n = sent(NotificationCategory.ORDER_DEADLINE_NEAR).get(0);

        assertEquals(NotificationSeverity.NORMAL, n.getSeverity());
        assertEquals(patient.getId(), n.getCaseRecordId());
        assertEquals(List.of("prism-lead", "prism-one", "prism-two"), recipients(n), "the Prism team, nobody at BMS");

        clock.set(Instant.parse("2026-10-20T22:30:00Z"));
        assertEquals(0, job.runOnce(), "nor later in the same hour");
    }

    // ------------------------------------------------------------ overdue

    @Test
    void theMomentTheDeadlinePassesThePrismTeamIsToldAtOnceEvenAfterClosing() {
        order(OrderStatus.REQUESTED);
        clock.set(DUE.plusSeconds(1)); // 6:00:01 PM: Prism has just closed

        assertEquals(1, job.runOnce());

        NotificationEntity n = sent(NotificationCategory.ORDER_OVERDUE).get(0);

        assertEquals(NotificationSeverity.HIGH, n.getSeverity());
        assertEquals(List.of("prism-lead", "prism-one", "prism-two"), recipients(n));
        assertEquals(0, sent(NotificationCategory.ORDER_ESCALATED).size(), "the lead is told when Prism is open again, not at night");
        assertEquals(0, job.runOnce());
    }

    @Test
    void remindersAndTheLeadEscalationWaitForPrismToOpenThenOnlyTheLeadIsEscalatedTo() {
        order(OrderStatus.IN_PROGRESS);
        clock.set(DUE.plusSeconds(1));
        job.runOnce();

        clock.set(Instant.parse("2026-10-21T02:00:00Z")); // Tuesday 9 PM: overdue 3 hours, closed
        assertEquals(0, job.runOnce(), "nothing at night");

        clock.set(Instant.parse("2026-10-21T13:00:00Z")); // Wednesday 8 AM: open, 14 hours overdue
        assertEquals(2, job.runOnce(), "one reminder and one escalation");

        List<NotificationEntity> escalated = sent(NotificationCategory.ORDER_ESCALATED);

        assertEquals(1, escalated.size());
        assertEquals(NotificationSeverity.HIGH, escalated.get(0).getSeverity());
        assertEquals(List.of("prism-lead"), recipients(escalated.get(0)), "the Prism lead only: an administrator in the Prism organization");

        assertEquals(2, sent(NotificationCategory.ORDER_OVERDUE).size(), "the first notice and the reminder");
        assertEquals(0, job.runOnce(), "run again at the same moment: nothing new");
    }

    @Test
    void theLeadIsToldOnlyAfterTheEscalationDelayNotTheMomentAnOrderGoesOverdueInOpeningHours() {
        PatientOrderEntity early = order(OrderStatus.IN_PROGRESS);
        early.setDueAt(Instant.parse("2026-10-20T19:00:00Z")); // 2 PM Central: an order due mid-afternoon
        orders.save(early);

        clock.set(Instant.parse("2026-10-20T19:30:00Z")); // 2:30 PM: 30 minutes overdue, Prism is open
        assertEquals(1, job.runOnce(), "the overdue notice only: no reminder yet (first period is four hours), no escalation yet (an hour)");
        assertEquals(0, sent(NotificationCategory.ORDER_ESCALATED).size());

        clock.set(Instant.parse("2026-10-20T20:05:00Z")); // 3:05 PM: an hour overdue
        assertEquals(1, job.runOnce(), "now the lead is told");
        assertEquals(List.of("prism-lead"), recipients(sent(NotificationCategory.ORDER_ESCALATED).get(0)));
    }

    @Test
    void aNewReminderIsSentEachReminderPeriodWhileItStaysOverdueAndOpen() {
        order(OrderStatus.REQUESTED);
        clock.set(Instant.parse("2026-10-21T13:00:00Z")); // Wednesday 8 AM, 14 h overdue: first notice, reminder 3, escalation
        assertEquals(3, job.runOnce());

        clock.set(Instant.parse("2026-10-21T15:00:00Z")); // 10 AM, 16 h overdue: the fourth four-hour period begins
        assertEquals(1, job.runOnce(), "one new reminder");
        assertEquals(0, job.runOnce());

        clock.set(Instant.parse("2026-10-21T16:30:00Z")); // 11:30 AM, 17.5 h: same period
        assertEquals(0, job.runOnce());

        clock.set(Instant.parse("2026-10-21T19:00:00Z")); // 2 PM, 20 h: next period
        assertEquals(1, job.runOnce());
        assertEquals(1, sent(NotificationCategory.ORDER_ESCALATED).size(), "the lead is escalated to once, not every period");
    }

    @Test
    void withoutLeadsInThePrismOrganizationEveryAdministratorIsUsedSoNothingIsLost() {
        jdbc.update("delete from app_user_directory where subject = 'prism-lead'");
        order(OrderStatus.REQUESTED);
        clock.set(Instant.parse("2026-10-21T13:00:00Z"));

        job.runOnce();

        assertEquals(List.of("bms-admin"), recipients(sent(NotificationCategory.ORDER_ESCALATED).get(0)));
    }

    // ------------------------------------------------------------ not for orders Prism is not working on

    @Test
    void aBlockedOrderIsNeverRemindedAboutOrEscalated() {
        order(OrderStatus.BLOCKED);

        clock.set(Instant.parse("2026-10-20T21:30:00Z"));
        assertEquals(0, job.runOnce(), "not even a warning");

        clock.set(Instant.parse("2026-10-21T13:00:00Z"));
        assertEquals(0, job.runOnce(), "overdue but blocked: waiting for something Prism cannot do");
        assertEquals(0, notifications.count());
    }

    @Test
    void anOrderThatIsUnblockedAfterItsDeadlineIsAnnouncedFromThen() {
        PatientOrderEntity blocked = order(OrderStatus.BLOCKED);

        clock.set(Instant.parse("2026-10-21T13:00:00Z"));
        assertEquals(0, job.runOnce());

        blocked.setStatus(OrderStatus.IN_PROGRESS);
        orders.save(blocked);

        assertEquals(3, job.runOnce(), "now it is Prism's again: overdue notice, reminder and escalation");
    }

    @Test
    void ordersHandedOverFinishedOrCancelledAreLeftAlone() {
        order(OrderStatus.READY_FOR_BMS);
        order(OrderStatus.COMPLETED);
        order(OrderStatus.CANCELLED);
        clock.set(Instant.parse("2026-10-22T13:00:00Z"));

        assertEquals(0, job.runOnce(), "Prism's clock stopped when it handed the order over");
    }

    @Test
    void aPatientPendingDeletionIsSkipped() {
        order(OrderStatus.REQUESTED);
        patient.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        cases.save(patient);
        clock.set(Instant.parse("2026-10-21T13:00:00Z"));

        assertEquals(0, job.runOnce());
    }

    // ------------------------------------------------------------ text and recording

    @Test
    void everyDeadlineNotificationIsGenericAndCarriesNoPatientOrOrderData() {
        PatientOrderEntity o = order(OrderStatus.REQUESTED);
        clock.set(Instant.parse("2026-10-21T13:00:00Z"));
        job.runOnce();

        for (NotificationEntity n : notifications.findAll()) {
            String text = n.getTitle() + " " + n.getBody();

            assertFalse(text.contains("Testpatient") || text.contains("TEST-DL1") || text.contains("Test Site"), text);
            assertFalse(text.contains("#") || text.contains(String.valueOf(o.getId()) + " "), "no order number: " + text);
            assertTrue(n.getDedupeKey().startsWith("ORDERDL:" + o.getId() + ":"), n.getDedupeKey());
        }
    }

    @Test
    void theScheduledRunIsRecordedAsAJobWithACountOnly() {
        order(OrderStatus.REQUESTED);
        clock.set(DUE.plusSeconds(1));

        job.run();

        assertEquals("1 new order notifications",
                jdbc.queryForObject("select detail from scheduled_job_run where job_name = ?", String.class, OrderDeadlineJob.JOB_NAME));
    }
}
