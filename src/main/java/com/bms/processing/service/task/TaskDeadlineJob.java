package com.bms.processing.service.task;

import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.repository.CaseTaskRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.task.TaskEvents.DeadlineKind;
import com.bms.processing.service.task.TaskEvents.TaskDeadline;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * Finds tasks that are close to, or past, their due time and publishes an event for each. The job repeats its findings
 * on every run on purpose: consumers de-duplicate (one notification per task per due time), so a restart or a missed run
 * never loses a reminder and never sends it twice.
 */
@Component
public class TaskDeadlineJob {

    public static final String JOB_NAME = "task-deadlines";
    /** A blocked task cannot be acted on: it is never reported as overdue or due soon (it shows in its own lists). */
    private static final EnumSet<TaskStatus> ACTIVE = EnumSet.of(TaskStatus.OPEN, TaskStatus.IN_PROGRESS);

    private final CaseTaskRepository tasks;
    private final ApplicationEventPublisher publisher;
    private final JobRunRecorder recorder;
    private final Clock clock;
    private final Duration dueSoon;
    private final long intervalSeconds;

    public TaskDeadlineJob(
            CaseTaskRepository tasks,
            ApplicationEventPublisher publisher,
            JobRunRecorder recorder,
            Clock clock,
            @Value("${prism.tasks.due-soon-hours:24}") long dueSoonHours,
            @Value("${prism.tasks.deadline-check-seconds:300}") long intervalSeconds
    ) {
        this.tasks = tasks;
        this.publisher = publisher;
        this.recorder = recorder;
        this.clock = clock;
        this.dueSoon = Duration.ofHours(Math.max(1, dueSoonHours));
        this.intervalSeconds = Math.max(30, intervalSeconds);
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.tasks.deadline-check-seconds:300}", initialDelayString = "60", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, this::publishDeadlines);
    }

    String publishDeadlines() {
        Instant now = clock.instant();

        // 10162026 the tasks of a patient order are announced by the order deadline job (different recipients, escalation)
        List<CaseTaskEntity> overdue = tasks.findByStatusInAndDueAtBefore(ACTIVE, now).stream()
                .filter(t -> t.getSourceType() != com.bms.processing.model.TaskSource.ORDER).toList();
        List<CaseTaskEntity> soon = tasks.findByStatusInAndDueAtBetween(ACTIVE, now, now.plus(dueSoon)).stream()
                .filter(t -> t.getSourceType() != com.bms.processing.model.TaskSource.ORDER).toList();

        overdue.forEach(t -> publish(t, DeadlineKind.OVERDUE));
        soon.forEach(t -> publish(t, DeadlineKind.DUE_SOON));

        return overdue.size() + " overdue, " + soon.size() + " due soon";
    }

    private void publish(CaseTaskEntity task, DeadlineKind kind) {
        publisher.publishEvent(new TaskDeadline(task.getId(), kind, task.getDueAt(), task.getAssigneeUserId(), task.getCreatedByUserId()));
    }
}
