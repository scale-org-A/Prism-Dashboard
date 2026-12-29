package com.bms.processing.service.notification;

import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.service.EmailService;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.support.MutableClock;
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
import java.util.List;

import static com.bms.processing.service.notification.NotificationFixtures.T0;
import static com.bms.processing.service.notification.NotificationFixtures.user;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({OutboxDispatcher.class, OutboxStore.class, NotificationPublisher.class, EmailOutboxService.class,
        NotificationBroadcaster.class, JobRunRecorder.class, OutboxDispatcherTest.Config.class})
class OutboxDispatcherTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired OutboxDispatcher dispatcher;
    @Autowired EmailOutboxRepository outbox;
    @Autowired com.bms.processing.repository.EmailDeliveryAttemptRepository attempts;
    @Autowired NotificationRepository notifications;
    @Autowired AppUserRepository users;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean EmailService emailService;

    @BeforeEach
    void setUp() {
        clock.set(T0);
        user(users, "sys1", "SYSTEM_ADMIN", "", "sys1@example.test");
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from email_delivery_attempt");
        jdbc.update("delete from email_outbox");
        jdbc.update("delete from user_notification");
        jdbc.update("delete from notification");
        jdbc.update("delete from app_user_directory");
        Mockito.reset(emailService);
    }

    private Long queue(EmailOutboxStatus status) {
        EmailOutboxEntity e = new EmailOutboxEntity();
        e.setToAddresses("a@example.test, b@example.test");
        e.setSubject("Subject");
        e.setBody("Body");
        e.setStatus(status);
        e.setAttempts(0);
        e.setNextAttemptAt(clock.instant());
        e.setCreatedAt(clock.instant());

        return outbox.save(e).getId();
    }

    private EmailOutboxEntity row(Long id) {
        return outbox.findById(id).orElseThrow();
    }

    @Test
    void aDueEmailIsSentToEveryRecipientAndMarkedSent() throws Exception {
        Long id = queue(EmailOutboxStatus.PENDING);

        var result = dispatcher.runOnce();

        assertEquals(new OutboxDispatcher.Result(1, 0, 0), result);
        verify(emailService).sendEmail(List.of("a@example.test", "b@example.test"), List.of(), "Subject", "Body");
        assertEquals(EmailOutboxStatus.SENT, row(id).getStatus());
        assertEquals(T0, row(id).getSentAt());
    }

    @Test
    void anEmailThatIsNotDueYetIsLeftAlone() throws Exception {
        Long id = queue(EmailOutboxStatus.PENDING);
        EmailOutboxEntity e = row(id);
        e.setNextAttemptAt(T0.plus(Duration.ofMinutes(5)));
        outbox.save(e);

        assertEquals(new OutboxDispatcher.Result(0, 0, 0), dispatcher.runOnce());

        verify(emailService, never()).sendEmail(anyList(), anyList(), anyString(), anyString());
        assertEquals(EmailOutboxStatus.PENDING, row(id).getStatus());
    }

    @Test
    void aFailureIsRetriedLaterWithBackoffAndThenSucceeds() throws Exception {
        Long id = queue(EmailOutboxStatus.PENDING);
        doThrow(new IllegalStateException("smtp down for someone@example.test")).when(emailService).sendEmail(anyList(), anyList(), anyString(), anyString());

        assertEquals(new OutboxDispatcher.Result(0, 1, 0), dispatcher.runOnce());

        EmailOutboxEntity after = row(id);
        assertEquals(EmailOutboxStatus.PENDING, after.getStatus());
        assertEquals(1, after.getAttempts());
        assertEquals(T0.plus(Duration.ofMinutes(1)), after.getNextAttemptAt());
        assertEquals("java.lang.IllegalStateException", after.getLastErrorType(), "only the exception type is kept, never its message");

        // not due yet
        assertEquals(new OutboxDispatcher.Result(0, 0, 0), dispatcher.runOnce());

        Mockito.reset(emailService);
        clock.set(T0.plus(Duration.ofMinutes(1)));

        assertEquals(new OutboxDispatcher.Result(1, 0, 0), dispatcher.runOnce());
        assertEquals(EmailOutboxStatus.SENT, row(id).getStatus());
        assertEquals(2, row(id).getAttempts());
        assertNull(row(id).getLastErrorType());
    }

    @Test
    void theDelayGrowsWithEachFailedAttempt() {
        assertEquals(Duration.ofMinutes(1), OutboxStore.delayAfter(1));
        assertEquals(Duration.ofMinutes(2), OutboxStore.delayAfter(2));
        assertEquals(Duration.ofMinutes(5), OutboxStore.delayAfter(3));
        assertEquals(Duration.ofMinutes(240), OutboxStore.delayAfter(8));
        assertEquals(Duration.ofMinutes(240), OutboxStore.delayAfter(50), "the last delay repeats");
    }

    @Test
    void afterTheLastAttemptTheEmailFailsAndAdministratorsAreToldExactlyOnce() throws Exception {
        Long id = queue(EmailOutboxStatus.PENDING);
        doThrow(new IllegalStateException("x")).when(emailService).sendEmail(anyList(), anyList(), anyString(), anyString());

        int terminal = 0;

        for (int i = 0; i < 8; i++) {
            clock.set(clock.instant().plus(Duration.ofHours(5)));
            terminal += dispatcher.runOnce().failed();
        }

        assertEquals(1, terminal);
        assertEquals(EmailOutboxStatus.FAILED, row(id).getStatus());
        assertEquals(8, row(id).getAttempts());
        assertEquals(1, notifications.findAll().stream().filter(n -> n.getCategory() == NotificationCategory.EMAIL_DELIVERY_FAILED).count());

        // 10192026 the notice sends the administrator to the page by its current name
        String notice = notifications.findAll().stream().filter(n -> n.getCategory() == NotificationCategory.EMAIL_DELIVERY_FAILED)
                .findFirst().orElseThrow().getBody();
        org.junit.jupiter.api.Assertions.assertTrue(notice.contains("Open Alerts under Administration"), notice);
        org.junit.jupiter.api.Assertions.assertFalse(notice.contains("Notification Center"), notice);

        // a failed email is no longer picked up, and does not raise a second notification
        clock.set(clock.instant().plus(Duration.ofDays(2)));
        assertEquals(new OutboxDispatcher.Result(0, 0, 0), dispatcher.runOnce());
        assertEquals(1, notifications.count());
    }

    @Test
    void theFailureNotificationContainsNoRecipientOrSubjectOfTheEmail() throws Exception {
        queue(EmailOutboxStatus.PENDING);
        doThrow(new IllegalStateException("x")).when(emailService).sendEmail(anyList(), anyList(), anyString(), anyString());

        for (int i = 0; i < 8; i++) {
            clock.set(clock.instant().plus(Duration.ofHours(5)));
            dispatcher.runOnce();
        }

        var n = notifications.findAll().get(0);
        assertFalse((n.getTitle() + n.getBody()).contains("example.test"));
        assertFalse((n.getTitle() + n.getBody()).contains("Subject"));
    }

    @Test
    void anEmailAbandonedMidSendByACrashIsReleasedAndSentNotLost() throws Exception {
        Long id = queue(EmailOutboxStatus.SENDING);
        EmailOutboxEntity e = row(id);
        e.setClaimedAt(T0.minus(Duration.ofMinutes(11)));
        e.setAttempts(1);
        outbox.save(e);

        assertEquals(new OutboxDispatcher.Result(1, 0, 0), dispatcher.runOnce());
        assertEquals(EmailOutboxStatus.SENT, row(id).getStatus());
    }

    @Test
    void anEmailThatIsBeingSentRightNowIsNotReleased() throws Exception {
        Long id = queue(EmailOutboxStatus.SENDING);
        EmailOutboxEntity e = row(id);
        e.setClaimedAt(T0.minus(Duration.ofMinutes(1)));
        outbox.save(e);

        assertEquals(new OutboxDispatcher.Result(0, 0, 0), dispatcher.runOnce());

        verify(emailService, never()).sendEmail(any(), any(), anyString(), anyString());
        assertEquals(EmailOutboxStatus.SENDING, row(id).getStatus());
    }

    @Test
    void discardedAndSentEmailsAreNeverSent() throws Exception {
        queue(EmailOutboxStatus.DISCARDED);
        queue(EmailOutboxStatus.SENT);

        assertEquals(new OutboxDispatcher.Result(0, 0, 0), dispatcher.runOnce());

        verify(emailService, never()).sendEmail(any(), any(), anyString(), anyString());
        assertTrue(outbox.count() == 2);
    }
    // ------------------------------------------------------------ the record of every attempt (10182026)

    @Test
    void everyAttemptIsRecordedWithItsOutcomeAndOnlyTheExceptionTypeOfAFailure() throws Exception {
        Long id = queue(EmailOutboxStatus.PENDING);
        doThrow(new IllegalStateException("smtp down for someone@example.test")).when(emailService).sendEmail(anyList(), anyList(), anyString(), anyString());

        dispatcher.runOnce();

        Mockito.reset(emailService);
        clock.set(T0.plus(Duration.ofMinutes(1)));
        dispatcher.runOnce();

        var tries = attempts.findByOutboxIdOrderByAttemptNoAsc(id);

        assertEquals(2, tries.size());
        assertEquals(List.of(1, 2), tries.stream().map(a -> a.getAttemptNo()).toList());
        assertEquals(List.of("FAILED", "SENT"), tries.stream().map(a -> a.getOutcome()).toList());
        assertEquals("java.lang.IllegalStateException", tries.get(0).getErrorType());
        assertNull(tries.get(1).getErrorType());
        assertEquals(T0, tries.get(0).getAttemptedAt());
        assertEquals(T0.plus(Duration.ofMinutes(1)), tries.get(1).getAttemptedAt());
        assertTrue(tries.stream().noneMatch(a -> String.valueOf(a.getErrorType()).contains("@")), "an address never reaches the record");
    }

    @Test
    void anEmailThatNeverSucceedsLeavesOneRecordPerAttemptUpToTheLimit() throws Exception {
        Long id = queue(EmailOutboxStatus.PENDING);
        doThrow(new IllegalStateException("down")).when(emailService).sendEmail(anyList(), anyList(), anyString(), anyString());

        for (int minute = 0; minute < 400 && row(id).getStatus() != EmailOutboxStatus.FAILED; minute += 30) {
            clock.set(T0.plus(Duration.ofMinutes(minute)));
            dispatcher.runOnce();
        }

        assertEquals(EmailOutboxStatus.FAILED, row(id).getStatus());
        assertEquals(row(id).getAttempts(), attempts.findByOutboxIdOrderByAttemptNoAsc(id).size());
        assertTrue(attempts.findByOutboxIdOrderByAttemptNoAsc(id).stream().allMatch(a -> "FAILED".equals(a.getOutcome())));
    }

    @Test
    void anEmailTheRuleSwitchOffCancelledIsNeverAttempted() throws Exception {
        Long id = queue(EmailOutboxStatus.DISCARDED);

        assertEquals(new OutboxDispatcher.Result(0, 0, 0), dispatcher.runOnce());

        verify(emailService, never()).sendEmail(anyList(), anyList(), anyString(), anyString());
        assertEquals(0, attempts.findByOutboxIdOrderByAttemptNoAsc(id).size());
    }
}
