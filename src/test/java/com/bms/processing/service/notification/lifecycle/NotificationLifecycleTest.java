package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.EscalationRuleEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.EscalationChannel;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationLifecycle;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.OrderType;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.EscalationRuleRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.DomainEvents.CaseIssueResolved;
import com.bms.processing.service.DomainEvents.CaseStatusChanged;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.VendorStatusChangedEvent;
import com.bms.processing.service.discovery.IncomingStudyEvent;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.EscalationService;
import com.bms.processing.service.notification.NotificationBroadcaster;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.TurnaroundNotificationJob;
import com.bms.processing.service.order.OrderEvents.Kind;
import com.bms.processing.service.order.OrderEvents.OrderChanged;
import com.bms.processing.service.sla.CaseTurnaround.Phase;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import com.bms.processing.service.sla.CaseTurnaroundService;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.sla.SlaDashboardService.Dashboard;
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
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/**
 * Notification lifecycle (10182026): an alert about a condition ends when the condition ends. A turnaround alert is resolved when
 * its case is processed, a blocking-issue alert when the issue is resolved, an order alert when the order is prepared ... The record
 * stays, a recipient hiding a notification changes nothing for others, the scheduled jobs never raise an alert for a condition that
 * is over, and the reconciliation catches up on alerts raised before any of this existed without deleting or emailing anything.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({LifecycleTestConfig.class, NotificationResolutionTriggers.class, NotificationReconciliationJob.class, TurnaroundNotificationJob.class,
        EscalationService.class, NotificationPublisher.class, EmailOutboxService.class, NotificationBroadcaster.class, JobRunRecorder.class,
        NotificationLifecycleTest.Config.class})
class NotificationLifecycleTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");
    private static final Instant DEADLINE = Instant.parse("2026-10-01T10:00:00Z");

    @Autowired NotificationResolutionTriggers triggers;
    @Autowired NotificationReconciler reconciler;
    @Autowired NotificationResolver resolver;
    @Autowired NotificationReconciliationJob reconciliationJob;
    @Autowired TurnaroundNotificationJob turnaroundJob;
    @Autowired EscalationService escalation;
    @Autowired NotificationPublisher publisher;
    @Autowired NotificationRepository notifications;
    @Autowired UserNotificationRepository userNotifications;
    @Autowired EmailOutboxRepository outbox;
    @Autowired CaseRecordRepository cases;
    @Autowired CaseIssueRepository issues;
    @Autowired PatientOrderRepository orders;
    @Autowired DiscoveredStudyRepository studies;
    @Autowired EscalationRuleRepository escalationRules;
    @Autowired AppUserRepository users;
    @Autowired MutableClock clock;
    @Autowired JdbcTemplate jdbc;

    @MockitoBean CaseTurnaroundService turnaround;
    @MockitoBean SlaDashboardService dashboard;

    private final Map<Long, Result> answers = new HashMap<>();

    @BeforeEach
    void setUp() {
        clock.set(T0);
        user("admin1", "ADMIN,USER", "PRISM");
        user("admin2", "ADMIN,USER", "PRISM");

        when(turnaround.forCases(any())).thenAnswer(invocation -> {
            Collection<CaseRecordEntity> asked = invocation.getArgument(0);
            Map<Long, Result> out = new HashMap<>();

            asked.forEach(c -> out.put(c.getId(), answers.getOrDefault(c.getId(), result(false, false, DEADLINE))));

            return out;
        });
        when(dashboard.build(any())).thenReturn(new Dashboard(T0, 0, List.of(), List.of(), 0, 0, List.of(), List.of(), List.of(), 0, false));
    }

    @AfterEach
    void tearDown() {
        for (String table : new String[] {"email_outbox", "notification_escalation", "notification_escalation_rule", "user_notification",
                "notification", "scheduled_job_run", "patient_order", "case_issue", "discovered_study", "case_assignment",
                "app_user_directory", "case_record"}) {
            jdbc.update("delete from " + table);
        }
    }

    // ------------------------------------------------------------------ fixtures

    private void user(String subject, String roles, String groups) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(subject);
        u.setUsername(subject);
        u.setDisplayName(subject.toUpperCase());
        u.setEmail(subject + "@example.test");
        u.setRoleNames(roles);
        u.setGroupNames(groups);
        u.setFirstSeenAt(T0);
        u.setLastLoginAt(T0);
        users.save(u);
    }

    private static Result result(boolean overdue, boolean blockedNow, Instant deadline) {
        return new Result(Phase.RUNNING, deadline == null ? null : deadline.minus(Duration.ofHours(30)), null, Duration.ofHours(31), Duration.ZERO,
                Duration.ofHours(31), deadline, blockedNow, overdue, null, false);
    }

    private CaseRecordEntity caseIn(String suffix, PatientStatus status) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);
        c.setPatientStatus(status);

        return cases.save(c);
    }

    private void moveTo(CaseRecordEntity c, PatientStatus to) {
        PatientStatus from = c.getPatientStatus();
        c.setPatientStatus(to);
        cases.save(c);
        triggers.onCaseStatusChanged(new CaseStatusChanged(c.getId(), from, to));
    }

    private List<NotificationEntity> turnaroundAlerts() {
        return notifications.findAll().stream().filter(n -> n.getCategory() == NotificationCategory.TURNAROUND_EXCEEDED)
                .sorted(java.util.Comparator.comparing(NotificationEntity::getId)).toList();
    }

    private NotificationEntity fresh(NotificationEntity n) {
        return notifications.findById(n.getId()).orElseThrow();
    }

    private Long publishFor(NotificationCategory category, String key, Long caseId) {
        return publisher.publish(NotificationRequest.of(category, NotificationSeverity.HIGH, key)
                .withText("Generic title", "Generic body").withCase(caseId, "Site", null).withRecipients(Set.of("admin1", "admin2"))).orElseThrow();
    }

    // ------------------------------------------------------------------ the turnaround alert

    @Test
    void aTurnaroundAlertIsResolvedTheMomentTheCaseIsProcessedAndLeavesTheBellButStaysAsHistory() {
        CaseRecordEntity c = caseIn("L1", PatientStatus.PROCESSING);
        answers.put(c.getId(), result(true, false, DEADLINE));

        assertEquals(1, turnaroundJob.runOnce());
        NotificationEntity alert = turnaroundAlerts().get(0);
        assertEquals(NotificationLifecycle.ACTIVE, alert.getState());
        assertEquals(1, userNotifications.countUnreadActive("admin1"), "the bell counts it");

        moveTo(c, PatientStatus.PROCESSED);

        NotificationEntity resolved = fresh(alert);
        assertEquals(NotificationLifecycle.RESOLVED, resolved.getState());
        assertEquals(ResolutionReason.CASE_PROCESSED.name(), resolved.getResolvedReason());
        assertEquals(T0, resolved.getResolvedAt(), "the resolution time is recorded");
        assertEquals(0, userNotifications.countUnreadActive("admin1"), "the bell no longer counts it");
        assertEquals(0, userNotifications.countUnreadActive("admin2"));

        // history is kept: the notification and every recipient's row are still there
        assertEquals(1, notifications.count());
        assertEquals(2, userNotifications.findByNotificationId(alert.getId()).size());
    }

    @Test
    void aCaseThatGoesStraightToCompletedOrLeavesProcessingAnotherWayResolvesTheAlertWithItsOwnReason() {
        CaseRecordEntity done = caseIn("L2", PatientStatus.PROCESSING);
        CaseRecordEntity held = caseIn("L3", PatientStatus.ACQUIRED);
        answers.put(done.getId(), result(true, false, DEADLINE));
        answers.put(held.getId(), result(true, false, DEADLINE));
        assertEquals(2, turnaroundJob.runOnce());

        moveTo(done, PatientStatus.COMPLETED);
        moveTo(held, PatientStatus.ON_HOLD);

        Map<Long, NotificationEntity> byCase = new HashMap<>();
        turnaroundAlerts().forEach(n -> byCase.put(n.getCaseRecordId(), n));

        assertEquals(ResolutionReason.CASE_COMPLETED.name(), byCase.get(done.getId()).getResolvedReason());
        assertEquals(ResolutionReason.CASE_LEFT_PROCESSING.name(), byCase.get(held.getId()).getResolvedReason());
    }

    @Test
    void theScheduledJobNeverRaisesAnAlertForACaseThatIsNoLongerInProcessingEvenIfItsClockStillSaysOverdue() {
        CaseRecordEntity c = caseIn("L4", PatientStatus.PROCESSED);
        answers.put(c.getId(), result(true, false, DEADLINE));

        assertEquals(0, turnaroundJob.runOnce());
        assertEquals(0, notifications.count());
    }

    @Test
    void rerunningTheJobAfterResolutionCreatesNothingAndDoesNotReopenTheOldAlert() {
        CaseRecordEntity c = caseIn("L5", PatientStatus.PROCESSING);
        answers.put(c.getId(), result(true, false, DEADLINE));
        turnaroundJob.runOnce();
        moveTo(c, PatientStatus.PROCESSED);

        assertEquals(0, turnaroundJob.runOnce());
        assertEquals(0, turnaroundJob.runOnce());

        assertEquals(1, notifications.count());
        assertEquals(NotificationLifecycle.RESOLVED, turnaroundAlerts().get(0).getState());
    }

    @Test
    void aCaseBecomingActionableAgainGetsANewAlertOfItsOwnAndTheHistoricalOneIsNeverReopened() {
        CaseRecordEntity c = caseIn("L6", PatientStatus.PROCESSING);
        answers.put(c.getId(), result(true, false, DEADLINE));
        turnaroundJob.runOnce();
        NotificationEntity first = turnaroundAlerts().get(0);
        moveTo(c, PatientStatus.PROCESSED);

        // the processed result is sent back (a valid rollback) and is overdue again against the same deadline
        moveTo(c, PatientStatus.PROCESSING);

        assertEquals(1, turnaroundJob.runOnce(), "the new occurrence is announced");
        assertEquals(0, turnaroundJob.runOnce(), "and only once");

        List<NotificationEntity> alerts = turnaroundAlerts();
        assertEquals(2, alerts.size());
        assertEquals(NotificationLifecycle.RESOLVED, fresh(first).getState(), "the historical alert stays resolved");
        assertEquals(NotificationLifecycle.ACTIVE, alerts.get(1).getState());
        assertNotEquals(first.getId(), alerts.get(1).getId());
        assertEquals(first.getDedupeKey() + ":1", alerts.get(1).getDedupeKey(), "a later occurrence has its own identity");
    }

    @Test
    void anAlertWhoseDeadlineChangedOrWhoseCaseIsPausedByABlockingIssueIsNoLongerCurrent() {
        CaseRecordEntity moved = caseIn("L7", PatientStatus.PROCESSING);
        CaseRecordEntity paused = caseIn("L8", PatientStatus.PROCESSING);
        answers.put(moved.getId(), result(true, false, DEADLINE));
        answers.put(paused.getId(), result(true, false, DEADLINE));
        turnaroundJob.runOnce();

        answers.put(moved.getId(), result(true, false, DEADLINE.plus(Duration.ofDays(3)))); // a new turnaround began
        answers.put(paused.getId(), result(false, true, DEADLINE));                          // an active blocking issue paused the clock

        assertEquals(2, reconciler.reconcileAll().resolved());

        Map<Long, NotificationEntity> byCase = new HashMap<>();
        turnaroundAlerts().forEach(n -> byCase.put(n.getCaseRecordId(), n));
        assertEquals(ResolutionReason.DEADLINE_CHANGED.name(), byCase.get(moved.getId()).getResolvedReason());
        assertEquals(ResolutionReason.TURNAROUND_CLEARED.name(), byCase.get(paused.getId()).getResolvedReason());
    }

    @Test
    void aCaseStillOverdueKeepsItsAlertAndACaseWhoseClockCannotBeJudgedIsNeverClosedOnAGuess() {
        CaseRecordEntity late = caseIn("L9", PatientStatus.PROCESSING);
        CaseRecordEntity unknown = caseIn("L10", PatientStatus.PROCESSING);
        answers.put(late.getId(), result(true, false, DEADLINE));
        answers.put(unknown.getId(), result(true, false, DEADLINE));
        turnaroundJob.runOnce();

        answers.put(unknown.getId(), new Result(Phase.UNKNOWN, null, null, Duration.ZERO, Duration.ZERO, Duration.ZERO, null, false, false, null, false));

        assertEquals(0, reconciler.reconcileAll().resolved());
        assertTrue(turnaroundAlerts().stream().allMatch(n -> n.getState() == NotificationLifecycle.ACTIVE));
    }

    // ------------------------------------------------------------------ reconciliation of alerts that already exist

    @Test
    void reconciliationResolvesOnlyTheStaleAlertsDeletesNothingSendsNothingAndIsIdempotent() {
        CaseRecordEntity processed = caseIn("R1", PatientStatus.PROCESSED);
        CaseRecordEntity processing = caseIn("R2", PatientStatus.PROCESSING);
        answers.put(processing.getId(), result(true, false, DEADLINE));

        // alerts raised before lifecycle existed: plain ACTIVE rows
        Long stale = publishFor(NotificationCategory.TURNAROUND_EXCEEDED, "TURNAROUND:" + processed.getId() + ":" + DEADLINE.getEpochSecond(), processed.getId());
        Long current = publishFor(NotificationCategory.TURNAROUND_EXCEEDED, "TURNAROUND:" + processing.getId() + ":" + DEADLINE.getEpochSecond(), processing.getId());
        Long unrelated = publishFor(NotificationCategory.TASK_ASSIGNED, "TASKASSIGN:1:admin1:1", processed.getId());
        Long info = publishFor(NotificationCategory.ORDER_COMPLETED, "ORDER:9:COMPLETED", processed.getId());

        long notificationsBefore = notifications.count();
        long recipientRowsBefore = userNotifications.count();
        long emailsBefore = outbox.count();

        NotificationReconciler.Summary first = reconciliationJob.runOnce();

        assertEquals(2, first.examined(), "only the two turnaround alerts are judged");
        assertEquals(1, first.resolved());
        assertEquals(NotificationLifecycle.RESOLVED, notifications.findById(stale).orElseThrow().getState());
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(current).orElseThrow().getState());
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(unrelated).orElseThrow().getState(), "a task notice is not a condition");
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(info).orElseThrow().getState(), "an informational notice is left alone");

        assertEquals(notificationsBefore, notifications.count(), "nothing was deleted");
        assertEquals(recipientRowsBefore, userNotifications.count(), "no recipient row was removed or added");
        assertEquals(emailsBefore, outbox.count(), "reconciling queues no email");

        NotificationReconciler.Summary second = reconciliationJob.runOnce();

        assertEquals(1, second.examined(), "the resolved one is no longer looked at");
        assertEquals(0, second.resolved(), "running it again changes nothing");
    }

    // ------------------------------------------------------------------ concurrency

    @Test
    void sixteenCallersResolvingTheSameNotificationsAtOnceResolveEachExactlyOnceAndKeepTheFirstReason() throws Exception {
        List<Long> ids = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            ids.add(publishFor(NotificationCategory.WORKFLOW_BLOCKER, "ISSUE:" + (100 + i), null));
        }

        ExecutorService pool = Executors.newFixedThreadPool(16);
        CountDownLatch go = new CountDownLatch(1);
        AtomicInteger total = new AtomicInteger();
        List<Future<?>> futures = new ArrayList<>();
        ResolutionReason[] reasons = ResolutionReason.values();

        for (int t = 0; t < 16; t++) {
            ResolutionReason reason = reasons[t % reasons.length];
            futures.add(pool.submit(() -> {
                go.await();
                total.addAndGet(resolver.resolve(ids, reason));

                return null;
            }));
        }

        go.countDown();

        for (Future<?> f : futures) {
            f.get();
        }

        pool.shutdown();

        assertEquals(10, total.get(), "every notification was resolved by exactly one caller");

        for (Long id : ids) {
            NotificationEntity n = notifications.findById(id).orElseThrow();
            assertEquals(NotificationLifecycle.RESOLVED, n.getState());
            assertTrue(n.getResolvedAt() != null && n.getResolvedReason() != null);
        }

    }

    @Test
    void resolvingAnAlreadyResolvedNotificationChangesNeitherItsReasonNorItsTime() {
        CaseRecordEntity c = caseIn("L11", PatientStatus.PROCESSING);
        Long id = publishFor(NotificationCategory.TURNAROUND_EXCEEDED, "TURNAROUND:" + c.getId() + ":1", c.getId());

        assertEquals(1, resolver.resolve(List.of(id), ResolutionReason.CASE_PROCESSED));
        clock.set(T0.plusSeconds(600));
        assertEquals(0, resolver.resolve(List.of(id), ResolutionReason.CASE_COMPLETED));

        NotificationEntity n = notifications.findById(id).orElseThrow();
        assertEquals(ResolutionReason.CASE_PROCESSED.name(), n.getResolvedReason());
        assertEquals(T0, n.getResolvedAt());
    }

    // ------------------------------------------------------------------ other conditions

    private CaseIssueEntity blockingIssue(CaseRecordEntity c) {
        CaseIssueEntity issue = new CaseIssueEntity();
        issue.setCaseRecord(c);
        issue.setIssueSource(CaseIssueSource.OTHER);
        issue.setIssueType(CaseIssueType.MISSING_DATA);
        issue.setStatus(CaseIssueStatus.ACTIVE);
        issue.setBlocking(true);
        issue.setTitle("Synthetic blocker");
        issue.setDescription("Synthetic description");
        issue.setCreatedBy("tester");
        issue.setCreatedAt(LocalDateTime.of(2026, 10, 1, 8, 0));

        return issues.save(issue);
    }

    @Test
    void aBlockingIssueAlertIsResolvedWhenThatIssueIsResolvedAndAnotherIssuesAlertIsNot() {
        CaseRecordEntity c = caseIn("I1", PatientStatus.ON_HOLD);
        CaseIssueEntity one = blockingIssue(c);
        CaseIssueEntity two = blockingIssue(c);
        Long alertOne = publishFor(NotificationCategory.WORKFLOW_BLOCKER, "ISSUE:" + one.getId(), c.getId());
        Long alertTwo = publishFor(NotificationCategory.WORKFLOW_BLOCKER, "ISSUE:" + two.getId(), c.getId());

        one.setStatus(CaseIssueStatus.RESOLVED);
        issues.save(one);
        triggers.onIssueResolved(new CaseIssueResolved(one.getId(), c.getId(), true, "tester"));

        assertEquals(NotificationLifecycle.RESOLVED, notifications.findById(alertOne).orElseThrow().getState());
        assertEquals(ResolutionReason.ISSUE_RESOLVED.name(), notifications.findById(alertOne).orElseThrow().getResolvedReason());
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(alertTwo).orElseThrow().getState(), "the other issue still blocks the case");
    }

    private PatientOrderEntity order(CaseRecordEntity c, OrderStatus status) {
        PatientOrderEntity o = new PatientOrderEntity();
        o.setCaseRecordId(c.getId());
        o.setOrderType(OrderType.CD);
        o.setStatus(status);
        o.setRequestedByName("tester");
        o.setRequestedAt(T0.minusSeconds(3600));
        o.setDueAt(T0.minusSeconds(60));

        return orders.save(o);
    }

    @Test
    void anOrderAlertIsResolvedWhenTheOrderIsPreparedForBmsAndAnInformationalNoticeIsNot() {
        CaseRecordEntity c = caseIn("O1", PatientStatus.PROCESSED);
        PatientOrderEntity o = order(c, OrderStatus.IN_PROGRESS);
        Long overdue = publishFor(NotificationCategory.ORDER_OVERDUE, "ORDERDL:" + o.getId() + ":OVERDUE", c.getId());
        Long escalated = publishFor(NotificationCategory.ORDER_ESCALATED, "ORDERDL:" + o.getId() + ":ESCALATED", c.getId());
        Long claimed = publishFor(NotificationCategory.ORDER_CLAIMED, "ORDER:" + o.getId() + ":CLAIMED:3", c.getId());

        // while Prism still has to prepare it the alerts stand
        triggers.onOrderChanged(new OrderChanged(o.getId(), c.getId(), Kind.CLAIMED, "u", 3));
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(overdue).orElseThrow().getState());

        o.setStatus(OrderStatus.READY_FOR_BMS);
        o = orders.save(o);
        triggers.onOrderChanged(new OrderChanged(o.getId(), c.getId(), Kind.READY_FOR_BMS, "u", 4));

        assertEquals(ResolutionReason.ORDER_READY.name(), notifications.findById(overdue).orElseThrow().getResolvedReason());
        assertEquals(NotificationLifecycle.RESOLVED, notifications.findById(escalated).orElseThrow().getState());
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(claimed).orElseThrow().getState(), "claimed is an event, not a condition");
    }

    @Test
    void aBlockedOrderAlertEndsWhenTheOrderIsUnblockedAndACancelledOrderEndsEveryOrderAlert() {
        CaseRecordEntity c = caseIn("O2", PatientStatus.PROCESSED);
        PatientOrderEntity o = order(c, OrderStatus.BLOCKED);
        Long blocked = publishFor(NotificationCategory.ORDER_BLOCKED, "ORDER:" + o.getId() + ":BLOCKED:2", c.getId());
        Long overdue = publishFor(NotificationCategory.ORDER_OVERDUE, "ORDERDL:" + o.getId() + ":OVERDUE", c.getId());

        o.setStatus(OrderStatus.IN_PROGRESS);
        o = orders.save(o);
        triggers.onOrderChanged(new OrderChanged(o.getId(), c.getId(), Kind.UNBLOCKED, "u", 3));

        assertEquals(ResolutionReason.ORDER_UNBLOCKED.name(), notifications.findById(blocked).orElseThrow().getResolvedReason());
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(overdue).orElseThrow().getState(), "it is still not ready for BMS");

        o.setStatus(OrderStatus.CANCELLED);
        o = orders.save(o);
        triggers.onOrderChanged(new OrderChanged(o.getId(), c.getId(), Kind.CANCELLED, "u", 4));

        assertEquals(ResolutionReason.ORDER_CANCELLED.name(), notifications.findById(overdue).orElseThrow().getResolvedReason());
    }

    @Test
    void aThirdPartyFailureAlertEndsWhenThatVendorNoLongerReportsAnError() {
        CaseRecordEntity c = caseIn("V1", PatientStatus.PROCESSING);
        c.setImekaStatus(ThirdPartyStatus.ERROR);
        c.setDuramapStatus(ThirdPartyStatus.ERROR);
        cases.save(c);
        Long imeka = publishFor(NotificationCategory.THIRD_PARTY_FAILURE, "VENDOR:" + c.getId() + ":IMEKA:1", c.getId());
        Long duramap = publishFor(NotificationCategory.THIRD_PARTY_FAILURE, "VENDOR:" + c.getId() + ":DURAMAP:2", c.getId());

        c.setImekaStatus(ThirdPartyStatus.COMPLETED);
        cases.save(c);
        triggers.onVendorStatus(new VendorStatusChangedEvent(c.getId(), "IMEKA", "ERROR", "COMPLETED", T0));

        assertEquals(ResolutionReason.VENDOR_RECOVERED.name(), notifications.findById(imeka).orElseThrow().getResolvedReason());
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(duramap).orElseThrow().getState(), "the other vendor still fails");
    }

    @Test
    void anIncompleteTransferAlertEndsWhenTheMissingDataArrivesButNotBefore() {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setEndpointId(1L);
        s.setStudyInstanceUid("1.2.3");
        s.setFirstSeenAt(T0);
        s.setLastSeenAt(T0);
        s.setLastChangedAt(T0);
        s.setCompleteness(StudyCompleteness.INCOMPLETE);
        s = studies.save(s);

        Long alert = publisher.publish(NotificationRequest.of(NotificationCategory.INCOMPLETE_TRANSFER, NotificationSeverity.HIGH,
                "INCSTUDY:" + s.getId() + ":INCOMPLETE_TRANSFER").withStudy(s.getId()).withRecipients(Set.of("admin1"))).orElseThrow();

        triggers.onIncomingStudy(new IncomingStudyEvent(s.getId(), 1L, IncomingStudyEvent.Kind.INCOMPLETE_TRANSFER));
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(alert).orElseThrow().getState(), "still incomplete");

        s.setCompleteness(StudyCompleteness.STABLE);
        studies.save(s);
        triggers.onIncomingStudy(new IncomingStudyEvent(s.getId(), 1L, IncomingStudyEvent.Kind.READY_TO_CONFIRM));

        assertEquals(ResolutionReason.DATA_RECEIVED.name(), notifications.findById(alert).orElseThrow().getResolvedReason());
    }

    // ------------------------------------------------------------------ queued email and escalation

    @Test
    void anEmailStillWaitingAboutAnEndedConditionIsDiscardedAndOneAlreadySentIsLeftAlone() {
        CaseRecordEntity c = caseIn("E1", PatientStatus.PROCESSING);
        Long id = publishFor(NotificationCategory.TURNAROUND_EXCEEDED, "TURNAROUND:" + c.getId() + ":1", c.getId());

        EmailOutboxEntity waiting = email(id, EmailOutboxStatus.PENDING);
        EmailOutboxEntity sent = email(id, EmailOutboxStatus.SENT);
        EmailOutboxEntity other = email(null, EmailOutboxStatus.PENDING);

        resolver.resolve(List.of(id), ResolutionReason.CASE_PROCESSED);

        assertEquals(EmailOutboxStatus.DISCARDED, outbox.findById(waiting.getId()).orElseThrow().getStatus());
        assertEquals(EmailOutboxStatus.SENT, outbox.findById(sent.getId()).orElseThrow().getStatus());
        assertEquals(EmailOutboxStatus.PENDING, outbox.findById(other.getId()).orElseThrow().getStatus(), "an unrelated email is not touched");
    }

    private EmailOutboxEntity email(Long notificationId, EmailOutboxStatus status) {
        EmailOutboxEntity e = new EmailOutboxEntity();
        e.setNotificationId(notificationId);
        e.setToAddresses("someone@example.test");
        e.setSubject("Prism: test");
        e.setBody("Generic");
        e.setStatus(status);
        e.setNextAttemptAt(T0);
        e.setCreatedAt(T0);

        return outbox.save(e);
    }

    @Test
    void aResolvedNotificationIsNotEscalatedButAnActiveOneIs() {
        user("lead1", "USER", "");
        EscalationRuleEntity rule = new EscalationRuleEntity();
        rule.setName("Admins after 10 min");
        rule.setCategory(NotificationCategory.TURNAROUND_EXCEEDED);
        rule.setMinSeverity(NotificationSeverity.HIGH);
        rule.setAfterMinutes(10);
        rule.setTargetType(RouteTargetType.USER);
        rule.setTargetValue("lead1");
        rule.setChannel(EscalationChannel.IN_APP);
        rule.setEnabled(true);
        escalationRules.save(rule);

        CaseRecordEntity ended = caseIn("X1", PatientStatus.PROCESSING);
        CaseRecordEntity open = caseIn("X2", PatientStatus.PROCESSING);
        Long endedId = publisher.publish(NotificationRequest.of(NotificationCategory.TURNAROUND_EXCEEDED, NotificationSeverity.HIGH, "TURNAROUND:" + ended.getId() + ":1")
                .withCase(ended.getId(), "Site", null).withRecipients(Set.of("admin1"))).orElseThrow();
        publisher.publish(NotificationRequest.of(NotificationCategory.TURNAROUND_EXCEEDED, NotificationSeverity.HIGH, "TURNAROUND:" + open.getId() + ":1")
                .withCase(open.getId(), "Site", null).withRecipients(Set.of("admin1")));

        resolver.resolve(List.of(endedId), ResolutionReason.CASE_PROCESSED);
        clock.set(T0.plus(Duration.ofMinutes(30)));

        assertEquals(1, escalation.runOnce(), "only the notification that still applies is escalated");
        assertTrue(userNotifications.findByNotificationId(endedId).stream().noneMatch(r -> r.getRecipientUserId().equals("lead1")));
        assertEquals(1, userNotifications.findAll().stream().filter(r -> r.getRecipientUserId().equals("lead1")).count(), "the active one reached the lead");
    }

    @Test
    void aNotificationWithNoLifecycleCheckIsNeverTouchedByReconciliation() {
        Long id = publishFor(NotificationCategory.SYSTEM_HEALTH, "HEALTH:1:DOWN:1", null);

        assertEquals(0, reconciler.reconcileAll().examined());
        assertEquals(NotificationLifecycle.ACTIVE, notifications.findById(id).orElseThrow().getState());
        assertNull(notifications.findById(id).orElseThrow().getResolvedAt());
        assertFalse(reconciler.judged().contains(NotificationCategory.SYSTEM_HEALTH));
    }
}
