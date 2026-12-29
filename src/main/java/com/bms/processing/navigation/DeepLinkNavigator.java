package com.bms.processing.navigation;

import com.bms.processing.components.CaseRecordDialog;
import com.bms.processing.components.CaseRecordDialogFactory;
import com.bms.processing.components.TaskDialog;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.OrganizationAccessPolicy;
import com.bms.processing.service.UserDirectoryService;
import com.bms.processing.service.discovery.IncomingStudyService;
import com.bms.processing.service.task.TaskService;
import com.vaadin.flow.component.UI;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.Optional;

/**
 * 10202026 Carries out a {@link DeepLink}: the one place that opens "the thing this task or notification is about", used by the Tasks
 * page, the notification bell and the Notifications page, so they can never disagree.
 *
 * <p>Opening is all it does: it never completes a task, resolves an issue, acknowledges or dismisses a notification, or moves a case.
 * The patient is opened with the existing dialog (from {@link CaseRecordDialogFactory}), so every permission and read-only rule of that
 * dialog applies unchanged. A target that is gone, hidden (pending deletion) or not allowed is reported in plain words and nothing
 * else happens; the person is never shown an error page or a stack trace.
 */
@Component
public class DeepLinkNavigator {

    public enum Outcome { OPENED, NAVIGATED, UNAVAILABLE, FORBIDDEN, NOTHING_TO_OPEN }

    private final CaseRecordService cases;
    private final CaseRecordDialogFactory dialogs;
    private final IncomingStudyService studies;
    private final TaskService tasks;
    private final UserDirectoryService directory;
    private final CurrentUserService currentUser;
    private final OrganizationAccessPolicy organizations;

    public DeepLinkNavigator(CaseRecordService cases, CaseRecordDialogFactory dialogs, IncomingStudyService studies, TaskService tasks,
                             UserDirectoryService directory, CurrentUserService currentUser, OrganizationAccessPolicy organizations) {
        this.cases = cases;
        this.dialogs = dialogs;
        this.studies = studies;
        this.tasks = tasks;
        this.directory = directory;
        this.currentUser = currentUser;
        this.organizations = organizations;
    }

    /** @param afterChange run after the opened dialog changed something (so the page behind it can refresh); may be null */
    public Outcome open(DeepLink link, Runnable afterChange) {
        if (link == null || !link.isNavigable()) {
            UiFormat.error("There is nothing to open for this item.");

            return Outcome.NOTHING_TO_OPEN;
        }

        try {
            return switch (link.kind()) {
                case PATIENT -> openPatient(link, afterChange);
                case STUDY -> openStudy(link);
                case TASK -> openTask(link, afterChange);
                case ROUTE -> openRoute(link);
                case NONE -> Outcome.NOTHING_TO_OPEN;
            };
        } catch (AccessDeniedException ex) {
            UiFormat.error("You do not have access to that.");

            return Outcome.FORBIDDEN;
        }
    }

    private Outcome openPatient(DeepLink link, Runnable afterChange) {
        Optional<CaseRecordEntity> found = cases.findActiveById(link.caseId());

        if (found.isEmpty()) {
            UiFormat.error("That patient is no longer available.");

            return Outcome.UNAVAILABLE;
        }

        CaseRecordEntity record = found.get();

        if (!organizations.canAccess(record, currentUser.getOrganizationGroups())) {
            UiFormat.error("You do not have access to that patient.");

            return Outcome.FORBIDDEN;
        }

        CaseRecordDialog dialog = dialogs.create(record, CaseRecordDialog.modeFor(record.getPatientStatus()), afterChange, null);
        String problem = dialog.focus(link.tab(), link.orderId(), link.issueId());

        if (problem != null) {
            UiFormat.error(problem);
        }

        dialog.open();

        return Outcome.OPENED;
    }

    private Outcome openStudy(DeepLink link) {
        if (studies.get(link.studyId()).isEmpty()) {
            UiFormat.error("That study is no longer available.");

            return Outcome.UNAVAILABLE;
        }

        UI.getCurrent().navigate("upcoming", com.vaadin.flow.router.QueryParameters.simple(java.util.Map.of("study", String.valueOf(link.studyId()))));

        return Outcome.NAVIGATED;
    }

    private Outcome openTask(DeepLink link, Runnable afterChange) {
        Optional<CaseTaskEntity> task = tasks.get(link.taskId());

        if (task.isEmpty()) {
            UiFormat.error("That task no longer exists.");

            return Outcome.UNAVAILABLE;
        }

        DeepLink target = DeepLinks.forTask(task.get());

        // a task that belongs to a patient opens the patient; one that belongs to nobody opens as the task itself
        if (target.isNavigable() && target.kind() != DeepLink.Kind.TASK) {
            return open(target, afterChange);
        }

        TaskDialog.forExisting(task.get(), null, tasks, directory, currentUser, afterChange == null ? () -> { } : afterChange).open();

        return Outcome.OPENED;
    }

    private Outcome openRoute(DeepLink link) {
        UI.getCurrent().navigate(link.route());

        return Outcome.NAVIGATED;
    }
}
