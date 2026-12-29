package com.bms.processing.service.order;

import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.CaseTaskEventEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskScope;
import com.bms.processing.model.TaskSource;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.CaseTaskEventRepository;
import com.bms.processing.repository.CaseTaskRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.List;

/**
 * Keeps the tasks generated for an order in step with it: one fulfilment task for Prism while Prism has work to do and one
 * review task for BMS once the order is ready. Internal engine: the order service has already decided that the caller may
 * act, so nothing here is secured again, and nothing here is reachable from the UI.
 *
 * Every task has a fixed reference ({@code order:<id>:fulfil} or {@code order:<id>:review}) and the database allows only one
 * task per reference, so a retry, a double click or two nodes can never create a second task. All methods join the
 * order service's transaction: the order and its tasks are saved together or not at all.
 *
 * Tasks created here belong to a team and are not assigned to anyone; the person who claims the order is recorded on the
 * task. TaskService refuses to change these tasks, so they can only follow their order.
 */
@Component
public class OrderTasks {

    public static final String PRISM_TEAM = "PRISM";
    public static final String BMS_TEAM = "BMS";
    static final String SYSTEM = "SYSTEM";

    private final CaseTaskRepository tasks;
    private final CaseTaskEventRepository events;
    private final Clock clock;

    public OrderTasks(CaseTaskRepository tasks, CaseTaskEventRepository events, Clock clock) {
        this.tasks = tasks;
        this.events = events;
        this.clock = clock;
    }

    public static String fulfilmentRef(Long orderId) {
        return "order:" + orderId + ":fulfil";
    }

    public static String reviewRef(Long orderId) {
        return "order:" + orderId + ":review";
    }

    /** Makes sure Prism's fulfilment task exists, and returns it. Calling it again returns the same task. */
    @Transactional(propagation = Propagation.MANDATORY)
    public CaseTaskEntity ensureFulfilment(PatientOrderEntity order) {
        return tasks.findBySourceTypeAndSourceRef(TaskSource.ORDER, fulfilmentRef(order.getId()))
                .orElseGet(() -> create(order, fulfilmentRef(order.getId()),
                        "Prepare " + order.getOrderType().label() + " order #" + order.getId(),
                        "Prepare the " + order.getOrderType().label() + " requested for this patient and hand it to BMS.",
                        TaskPriority.URGENT, PRISM_TEAM, order.getDueAt()));
    }

    /** Makes sure BMS's review task exists (created when the order becomes ready for BMS), and returns it. */
    @Transactional(propagation = Propagation.MANDATORY)
    public CaseTaskEntity ensureReview(PatientOrderEntity order) {
        return tasks.findBySourceTypeAndSourceRef(TaskSource.ORDER, reviewRef(order.getId()))
                .orElseGet(() -> create(order, reviewRef(order.getId()),
                        "Complete " + order.getOrderType().label() + " order #" + order.getId(),
                        "Prism has prepared this order. Check it, deliver it and mark the order completed.",
                        TaskPriority.HIGH, BMS_TEAM, null));
    }

    /** The fulfilment task follows the order: held by the person who claimed it, blocked while the order is blocked. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void syncFulfilment(PatientOrderEntity order) {
        tasks.findBySourceTypeAndSourceRef(TaskSource.ORDER, fulfilmentRef(order.getId())).ifPresent(task -> {
            if (task.getStatus().isClosed()) {
                return;
            }

            TaskStatus wanted = order.getStatus() == OrderStatus.BLOCKED ? TaskStatus.BLOCKED
                    : order.getClaimedByUserId() != null ? TaskStatus.IN_PROGRESS : TaskStatus.OPEN;
            boolean changed = false;

            if (!java.util.Objects.equals(task.getAssigneeUserId(), order.getClaimedByUserId())) {
                task.setAssigneeUserId(order.getClaimedByUserId());
                task.setAssigneeName(order.getClaimedByName());
                changed = true;
            }

            if (task.getStatus() != wanted) {
                event(task, "STATUS", task.getStatus().name(), wanted.name(), null, order.getClaimedByName());
                task.setStatus(wanted);
                changed = true;
            }

            if (changed) {
                task.setUpdatedAt(clock.instant());
                tasks.save(task);
            }
        });
    }

    /** Closes the order's open tasks: completed when the work they stand for is done, canceled when the order is called off. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void closeFulfilment(PatientOrderEntity order, TaskStatus closedAs, String actor) {
        close(tasks.findBySourceTypeAndSourceRef(TaskSource.ORDER, fulfilmentRef(order.getId())), closedAs, actor);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void closeReview(PatientOrderEntity order, TaskStatus closedAs, String actor) {
        close(tasks.findBySourceTypeAndSourceRef(TaskSource.ORDER, reviewRef(order.getId())), closedAs, actor);
    }

    /** All tasks generated for the order, whatever their state (for the order's detail). */
    public List<CaseTaskEntity> tasksOf(Long orderId) {
        return java.util.stream.Stream.of(fulfilmentRef(orderId), reviewRef(orderId))
                .map(ref -> tasks.findBySourceTypeAndSourceRef(TaskSource.ORDER, ref))
                .flatMap(java.util.Optional::stream)
                .toList();
    }

    private void close(java.util.Optional<CaseTaskEntity> found, TaskStatus closedAs, String actor) {
        found.ifPresent(task -> {
            if (task.getStatus().isClosed()) {
                return;
            }

            Instant now = clock.instant();

            event(task, closedAs.name(), task.getStatus().name(), closedAs.name(), null, actor);
            task.setStatus(closedAs);
            task.setCompletedAt(now);
            task.setUpdatedAt(now);
            tasks.save(task);
        });
    }

    private CaseTaskEntity create(PatientOrderEntity order, String ref, String title, String description, TaskPriority priority,
                                  String team, Instant dueAt) {
        Instant now = clock.instant();
        CaseTaskEntity task = new CaseTaskEntity();

        task.setTitle(title);
        task.setDescription(description);
        task.setCaseRecordId(order.getCaseRecordId());
        task.setSiteName(order.getSiteName());
        task.setPriority(priority);
        task.setStatus(TaskStatus.OPEN);
        task.setScope(TaskScope.TEAM);
        task.setAssignedTeam(team);
        task.setDueAt(dueAt);
        task.setSourceType(TaskSource.ORDER);
        task.setSourceRef(ref);
        task.setCreatedByUserId(order.getRequestedByUserId());
        task.setCreatedByName(order.getRequestedByName());
        task.setCreatedAt(now);
        task.setUpdatedAt(now);

        CaseTaskEntity saved = tasks.save(task);

        event(saved, "CREATED", null, priority.name(), null, order.getRequestedByName());

        return saved;
    }

    private void event(CaseTaskEntity task, String type, String oldValue, String newValue, String note, String actor) {
        CaseTaskEventEntity event = new CaseTaskEventEntity();

        event.setTaskId(task.getId());
        event.setEventType(type);
        event.setOldValue(oldValue);
        event.setNewValue(newValue);
        event.setNote(note);
        event.setActor(actor == null ? SYSTEM : actor);
        event.setCreatedAt(clock.instant());
        events.save(event);
    }
}
