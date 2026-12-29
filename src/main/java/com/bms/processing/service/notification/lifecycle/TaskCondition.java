package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.CaseTaskRepository;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 10192026 Task deadline alerts ("approaching its deadline", "overdue") are about work that is still to be done, so they end when
 * the task is completed or cancelled, or when it is given a new due time (the alert was about the old one). The key is
 * {@code TASKDL:KIND:taskId:dueEpochSecond[:cycle]}.
 *
 * Tasks and notifications stay separate systems: this only reads the task and ends the alert; it never changes the task, never
 * deletes the notification, and judges only the deadline categories of the task it was asked about. "A task was assigned to you"
 * describes something that happened, not a condition, and is never resolved here. A blocked task stays as it is: its alert is not
 * closed on a guess. If a closed task is reopened while still past its due time, the deadline job raises a new alert of its own.
 */
@Component
public class TaskCondition implements ConditionCheck {

    private static final Set<NotificationCategory> DEADLINES = EnumSet.of(NotificationCategory.TASK_DUE_SOON, NotificationCategory.TASK_OVERDUE);

    private final CaseTaskRepository tasks;

    public TaskCondition(CaseTaskRepository tasks) {
        this.tasks = tasks;
    }

    @Override
    public Set<NotificationCategory> categories() {
        return DEADLINES;
    }

    @Override
    public Map<Long, ResolutionReason> ended(List<NotificationEntity> active) {
        Map<Long, ResolutionReason> ended = new HashMap<>();
        Map<Long, CaseTaskEntity> byId = tasks.findAllById(active.stream().map(TaskCondition::taskIdOf)
                        .filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(CaseTaskEntity::getId, Function.identity()));

        for (NotificationEntity n : active) {
            Long taskId = taskIdOf(n);
            Long dueStamp = ConditionCheck.idAt(n, 3);

            if (taskId == null || dueStamp == null) {
                continue; // the key is not understood: the alert stays active
            }

            CaseTaskEntity task = byId.get(taskId);

            if (task == null) {
                ended.put(n.getId(), ResolutionReason.CONDITION_ENDED);
            } else if (task.getStatus() == TaskStatus.COMPLETED) {
                ended.put(n.getId(), ResolutionReason.TASK_COMPLETED);
            } else if (task.getStatus() == TaskStatus.CANCELED) {
                ended.put(n.getId(), ResolutionReason.TASK_CANCELLED);
            } else if (dueStamp != (task.getDueAt() == null ? 0L : task.getDueAt().getEpochSecond())) {
                ended.put(n.getId(), ResolutionReason.TASK_DEADLINE_CHANGED);
            }
        }

        return ended;
    }

    /** The task the alert is about: the id in its key, which must agree with the task the notification itself points at. */
    private static Long taskIdOf(NotificationEntity n) {
        Long fromKey = ConditionCheck.idAt(n, 2);

        return fromKey != null && (n.getTaskId() == null || n.getTaskId().equals(fromKey)) ? fromKey : null;
    }
}
