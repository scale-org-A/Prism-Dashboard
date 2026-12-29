package com.bms.processing.service.order;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.lifecycle.NotificationReconciler;
import com.bms.processing.service.sla.PrismBusinessCalendar;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

/**
 * Watches the orders Prism still has to prepare and tells people as the deadline approaches and passes:
 *
 * <ol>
 *   <li><b>nearing</b> the deadline (default two hours before): once, to the Prism team</li>
 *   <li><b>overdue</b>: once, as soon as the deadline passes (critical), to the Prism team</li>
 *   <li><b>reminders</b> while it stays overdue, one per reminder period (default four hours), only while Prism is open</li>
 *   <li><b>escalation</b> to the Prism leads (administrators in the Prism organization) once an order has been overdue for
 *       the escalation delay (default an hour), only while Prism is open, so a deadline missed in the evening reaches the
 *       lead at the next opening instead of at night</li>
 * </ol>
 *
 * Only REQUESTED and IN_PROGRESS orders are looked at: a BLOCKED order is waiting for something Prism cannot do, so it is
 * never reminded about or escalated (it is looked at again once it is unblocked), and an order handed to BMS, completed or
 * cancelled has nothing left for Prism. A patient pending deletion is skipped.
 *
 * Every notification has a fixed dedupe key (order, step, and for reminders the period), so running the job again, twice
 * at once or after a restart announces nothing twice. Texts are generic; the order's details are never copied.
 */
@Component
public class OrderDeadlineJob {

    public static final String JOB_NAME = "order-deadlines";

    private static final Set<OrderStatus> PRISM_WORKING = EnumSet.of(OrderStatus.REQUESTED, OrderStatus.IN_PROGRESS);

    private final PatientOrderRepository orders;
    private final CaseRecordRepository cases;
    private final AppUserRepository users;
    private final NotificationPublisher publisher;
    private final JobRunRecorder recorder;
    private final NotificationReconciler reconciler;
    private final Clock clock;
    private final Duration warning;
    private final Duration reminderEvery;
    private final Duration escalateAfter;
    private final long intervalSeconds;

    public OrderDeadlineJob(
            PatientOrderRepository orders,
            CaseRecordRepository cases,
            AppUserRepository users,
            NotificationPublisher publisher,
            JobRunRecorder recorder,
            NotificationReconciler reconciler,
            Clock clock,
            @Value("${prism.orders.deadline-warning-minutes:120}") long warningMinutes,
            @Value("${prism.orders.overdue-reminder-minutes:240}") long reminderMinutes,
            @Value("${prism.orders.escalation-minutes:60}") long escalationMinutes,
            @Value("${prism.orders.deadline-check-seconds:300}") long intervalSeconds
    ) {
        this.orders = orders;
        this.cases = cases;
        this.users = users;
        this.publisher = publisher;
        this.recorder = recorder;
        this.reconciler = reconciler;
        this.clock = clock;
        this.warning = Duration.ofMinutes(Math.max(1, warningMinutes));
        this.reminderEvery = Duration.ofMinutes(Math.max(15, reminderMinutes));
        this.escalateAfter = Duration.ofMinutes(Math.max(0, escalationMinutes));
        this.intervalSeconds = Math.max(30, intervalSeconds);
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.orders.deadline-check-seconds:300}", initialDelayString = "90", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> runOnce() + " new order notifications");
    }

    /** @return how many new notifications were created */
    public int runOnce() {
        Instant now = clock.instant();
        boolean open = PrismBusinessCalendar.isOpen(now);
        int created = 0;
        List<String> leads = null;

        for (PatientOrderEntity order : orders.findByStatusInOrderByDueAtAsc(PRISM_WORKING)) {
            if (order.getDueAt() == null || pendingDeletion(order)) {
                continue;
            }

            Duration overdueFor = Duration.between(order.getDueAt(), now);

            if (overdueFor.isNegative() || overdueFor.isZero()) {
                if (Duration.between(now, order.getDueAt()).compareTo(warning) <= 0) {
                    created += publish(order, NotificationCategory.ORDER_DEADLINE_NEAR, "NEAR",
                            "A patient order is nearing its deadline",
                            "Prism must have a patient order ready soon. Open Tasks or the patient's Orders tab.", null);
                }

                continue;
            }

            created += publish(order, NotificationCategory.ORDER_OVERDUE, "OVERDUE",
                    "A patient order is overdue",
                    "A patient order is past its deadline and is not ready for BMS yet. Open the patient's Orders tab.", null);

            if (!open) {
                continue; // reminders and escalations wait for Prism to be open
            }

            long period = overdueFor.dividedBy(reminderEvery);

            if (period >= 1) {
                created += publish(order, NotificationCategory.ORDER_OVERDUE, "OVERDUE:R" + period,
                        "A patient order is still overdue",
                        "A patient order is still not ready for BMS after its deadline. Open the patient's Orders tab.", null);
            }

            if (overdueFor.compareTo(escalateAfter) >= 0) {
                if (leads == null) {
                    leads = leadsOfPrism();
                }

                created += publish(order, NotificationCategory.ORDER_ESCALATED, "ESCALATED",
                        "A patient order is overdue and needs attention",
                        "A patient order is still not ready after its deadline. Open the patient's Orders tab or Tasks to see who has it.",
                        leads);
            }
        }

        return created;
    }

    private int publish(PatientOrderEntity order, NotificationCategory category, String step, String title,
                        String body, List<String> explicitRecipients) {
        NotificationRequest request = NotificationRequest.of(category, "ORDERDL:" + order.getId() + ":" + step)
                .withText(title, body)
                .withOrder(order.getId())
                .withCase(order.getCaseRecordId(), order.getSiteName(), null)
                .withAttribute(NotificationRequest.ORDER_TYPE, order.getOrderType() == null ? null : order.getOrderType().name())
                .withAttribute(NotificationRequest.DEADLINE, order.getDueAt() == null ? null : String.valueOf(order.getDueAt().getEpochSecond()));

        if (explicitRecipients != null) {
            request = request.withRecipients(Set.copyOf(explicitRecipients));
        }

        if (publisher.publish(request).isPresent()) {
            // 10182026: the order may have been prepared while this run was deciding; confirm the new alert against its real state
            reconciler.reconcileCase(order.getCaseRecordId());

            return 1;
        }

        return 0;
    }

    /**
     * The Prism leads: administrators who belong to the Prism organization. If there are none, every administrator is used,
     * so that an escalation is never silently lost.
     */
    List<String> leadsOfPrism() {
        List<AppUserEntity> everyone = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
        List<String> leads = everyone.stream().filter(u -> u.hasRole("ADMIN") && u.inGroup("PRISM")).map(AppUserEntity::getSubject)
                .collect(Collectors.toList());

        if (leads.isEmpty()) {
            leads = everyone.stream().filter(u -> u.hasRole("ADMIN")).map(AppUserEntity::getSubject).collect(Collectors.toList());
        }

        return leads;
    }

    private boolean pendingDeletion(PatientOrderEntity order) {
        return cases.findById(order.getCaseRecordId()).map(CaseRecordEntity::isPendingDeletion).orElse(true);
    }
}
