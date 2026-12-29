package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationLifecycle;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.repository.NotificationRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Compares active notifications with the real state of the thing they were about and resolves the ones whose condition has
 * ended. It is the one place that decides, used three ways: for one case right after the case changed, for the whole table
 * on a schedule (which also repairs anything an event handler missed, for example after a crash) and for notifications
 * that were raised before lifecycle existed.
 *
 * It only ever resolves: nothing is deleted, no email is sent, no counter is reset, and a notification whose condition cannot
 * be judged stays active. Running it again changes nothing. Notifications of categories that no check knows (a task was
 * assigned, a share is expiring ...) are never touched.
 */
@Component
public class NotificationReconciler {

    private static final Logger log = LoggerFactory.getLogger(NotificationReconciler.class);

    /** How many active notifications were looked at and how many of them were resolved. */
    public record Summary(int examined, int resolved) {
        static final Summary NONE = new Summary(0, 0);
    }

    private final List<ConditionCheck> checks;
    private final NotificationRepository notifications;
    private final NotificationResolver resolver;

    public NotificationReconciler(List<ConditionCheck> checks, NotificationRepository notifications, NotificationResolver resolver) {
        this.checks = checks;
        this.notifications = notifications;
        this.resolver = resolver;
    }

    /** Every category some check can judge. */
    public Set<NotificationCategory> judged() {
        Set<NotificationCategory> all = EnumSet.noneOf(NotificationCategory.class);
        checks.forEach(c -> all.addAll(c.categories()));

        return all;
    }

    /** The whole table: the scheduled run, and the catch-up for notifications raised before lifecycle existed. */
    public Summary reconcileAll() {
        return run(notifications.findByStateAndCategoryIn(NotificationLifecycle.ACTIVE, judged()));
    }

    /** Only the notifications that concern one case, right after the case changed. */
    public Summary reconcileCase(Long caseId) {
        if (caseId == null) {
            return Summary.NONE;
        }

        return run(notifications.findByStateAndCaseRecordIdAndCategoryIn(NotificationLifecycle.ACTIVE, caseId, judged()));
    }

    /** Only the notifications that concern one discovered study. */
    public Summary reconcileStudy(Long studyId) {
        if (studyId == null) {
            return Summary.NONE;
        }

        return run(notifications.findByStateAndStudyIdAndCategoryIn(NotificationLifecycle.ACTIVE, studyId, judged()));
    }

    /** Only the notifications that concern one task, right after it was completed, cancelled, reopened or given a new due time. */
    public Summary reconcileTask(Long taskId) {
        if (taskId == null) {
            return Summary.NONE;
        }

        return run(notifications.findByStateAndTaskIdAndCategoryIn(NotificationLifecycle.ACTIVE, taskId, judged()));
    }

    /** Only some categories (a job that has just published can confirm its own new alerts). */
    public Summary reconcileCategories(Set<NotificationCategory> categories) {
        Set<NotificationCategory> wanted = EnumSet.noneOf(NotificationCategory.class);
        wanted.addAll(categories);
        wanted.retainAll(judged());

        return wanted.isEmpty() ? Summary.NONE : run(notifications.findByStateAndCategoryIn(NotificationLifecycle.ACTIVE, wanted));
    }

    private Summary run(List<NotificationEntity> active) {
        if (active.isEmpty()) {
            return Summary.NONE;
        }

        Map<ResolutionReason, List<Long>> byReason = new HashMap<>();

        for (ConditionCheck check : checks) {
            List<NotificationEntity> mine = new ArrayList<>();

            for (NotificationEntity n : active) {
                if (check.categories().contains(n.getCategory())) {
                    mine.add(n);
                }
            }

            if (mine.isEmpty()) {
                continue;
            }

            try {
                check.ended(mine).forEach((id, reason) -> byReason.computeIfAbsent(reason, r -> new ArrayList<>()).add(id));
            } catch (RuntimeException ex) {
                // one check failing must not stop the others; its notifications simply stay active until the next run
                log.warn("A notification condition check failed: {}", ex.getClass().getSimpleName());
            }
        }

        int resolved = 0;

        for (var entry : byReason.entrySet()) {
            resolved += resolver.resolve(entry.getValue(), entry.getKey());
        }

        return new Summary(active.size(), resolved);
    }
}
