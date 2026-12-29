package com.bms.processing.components;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.entity.CaseTaskEventEntity;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.model.TaskScope;
import com.bms.processing.model.TaskSource;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.UserDirectoryService;
import com.bms.processing.service.task.TaskService;
import com.bms.processing.service.task.TaskService.NewTask;
import com.bms.processing.service.task.TaskService.TaskEdit;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datetimepicker.DateTimePicker;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.time.ZoneId;
import java.util.List;

/**
 * Create, view and work a task. All rules live in {@link TaskService}; this dialog gathers input, shows what the
 * service says and offers only the actions the signed-in user can plausibly use. The service decides in the end.
 */
public class TaskDialog extends Dialog {

    /** Where a new task comes from; pre-fills the form. All fields are optional. */
    public record Origin(Long caseId, String caseLabel, Long issueId, TaskSource source, String sourceRef, String suggestedTitle) {
        public static Origin none() {
            return new Origin(null, null, null, TaskSource.MANUAL, null, null);
        }
    }

    private final TaskService tasks;
    private final CurrentUserService currentUser;
    private final Runnable onChange;
    private CaseTaskEntity task;

    private final TextField title = new TextField("Title");
    private final TextArea description = new TextArea("Description");
    private final Select<TaskPriority> priority = new Select<>();
    private final DateTimePicker due = new DateTimePicker("Due");
    private final ComboBox<AppUserEntity> assignee = new ComboBox<>("Assigned to");

    // 10162026 Phase 2.1: an individual task belongs to one person; a team task is claimed by a member of its team
    private final Select<TaskScope> scope = new Select<>();
    private final ComboBox<String> team = new ComboBox<>("Team");

    public static TaskDialog forNew(
            Origin origin, TaskService tasks, UserDirectoryService directory, CurrentUserService currentUser, Runnable onChange
    ) {
        return new TaskDialog(null, origin, tasks, directory, currentUser, onChange);
    }

    public static TaskDialog forExisting(
            CaseTaskEntity task, String caseLabel, TaskService tasks, UserDirectoryService directory, CurrentUserService currentUser, Runnable onChange
    ) {
        return new TaskDialog(task, new Origin(task.getCaseRecordId(), caseLabel, task.getRelatedIssueId(), task.getSourceType(),
                task.getSourceRef(), null), tasks, directory, currentUser, onChange);
    }

    private TaskDialog(
            CaseTaskEntity existing,
            Origin origin,
            TaskService tasks,
            UserDirectoryService directory,
            CurrentUserService currentUser,
            Runnable onChange
    ) {
        this.task = existing;
        this.tasks = tasks;
        this.currentUser = currentUser;
        this.onChange = onChange;

        boolean isNew = existing == null;
        setHeaderTitle(isNew ? "New task" : "Task #" + existing.getId());
        setWidth("760px");
        setMaxWidth("96vw");

        title.setWidthFull();
        title.setMaxLength(200);
        title.setRequired(true);
        description.setWidthFull();
        description.setMinHeight("90px");
        description.setHelperText("Do not enter patient names or identifiers in the title or description; link the case instead.");

        priority.setLabel("Priority");
        priority.setItems(TaskPriority.values());
        priority.setValue(TaskPriority.NORMAL);

        due.setStep(java.time.Duration.ofMinutes(15));

        List<AppUserEntity> people = directory.findActive();
        assignee.setItems(people);
        assignee.setItemLabelGenerator(AppUserEntity::label);
        assignee.setClearButtonVisible(true);

        if (existing != null) {
            title.setValue(existing.getTitle());
            description.setValue(existing.getDescription() == null ? "" : existing.getDescription());
            priority.setValue(existing.getPriority());
            due.setValue(existing.getDueAt() == null ? null : java.time.LocalDateTime.ofInstant(existing.getDueAt(), ZoneId.systemDefault()));
            people.stream().filter(p -> p.getSubject().equals(existing.getAssigneeUserId())).findFirst().ifPresent(assignee::setValue);
        } else if (origin.suggestedTitle() != null) {
            title.setValue(origin.suggestedTitle());
        }

        scope.setLabel("Scope");
        scope.setId("task-scope");
        scope.setItems(TaskScope.values());
        scope.setItemLabelGenerator(TaskScope::label);
        scope.setValue(existing == null ? TaskScope.INDIVIDUAL : existing.getScope());

        team.setId("task-team");
        java.util.Set<String> teams = new java.util.TreeSet<>(tasks.myTeams());
        teams.addAll(List.of("PRISM", "BMS"));
        team.setItems(teams);
        team.setValue(existing == null ? null : existing.getAssignedTeam());
        team.setVisible(scope.getValue() == TaskScope.TEAM);
        scope.addValueChangeListener(e -> team.setVisible(e.getValue() == TaskScope.TEAM));

        // scope and team are chosen when a task is created; afterwards they are shown, not edited (claiming is how it changes hands)
        if (existing != null) {
            scope.setReadOnly(true);
            team.setReadOnly(true);
        }

        FormLayout form = new FormLayout(title, description, priority, due, assignee, scope, team);
        form.setColspan(title, 2);
        form.setColspan(description, 2);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("520px", 2));

        VerticalLayout content = new VerticalLayout();
        content.setPadding(false);

        if (!isNew) {
            content.add(statusLine(existing));
        }

        // 10162026 a task generated by a patient order is moved only by its order
        boolean followsOrder = existing != null && existing.getSourceType() == TaskSource.ORDER;

        if (followsOrder) {
            Div note = new Div(new Span("This task follows its patient order, so it is assigned, paused with a reported issue and finished from the order: "
                    + "open the patient (Management, Patients), then the Orders tab."));
            note.setId("task-follows-order");
            note.addClassName("prism-card");
            content.add(note);
        }

        if (origin.caseLabel() != null) {
            Div link = new Div(new Span("Case: " + origin.caseLabel()));
            link.getStyle().set("color", "var(--lumo-secondary-text-color)");
            content.add(link);
        }

        if (origin.issueId() != null) {
            Div link = new Div(new Span("Linked to issue #" + origin.issueId()));
            link.getStyle().set("color", "var(--lumo-secondary-text-color)");
            content.add(link);
        }

        content.add(form);

        if (!isNew) {
            content.add(historySection(existing.getId()));
        }

        add(content);
        getFooter().add(footer(isNew, origin));

        if (existing != null && existing.getStatus().isClosed()) {
            title.setReadOnly(true);
            description.setReadOnly(true);
            priority.setReadOnly(true);
            due.setReadOnly(true);
            assignee.setReadOnly(true);
        }

        if (!currentUser.canEdit() && !currentUser.isBms()) {
            title.setReadOnly(true);
            description.setReadOnly(true);
            priority.setReadOnly(true);
            due.setReadOnly(true);
            assignee.setReadOnly(true);
        }

        if (followsOrder) {
            title.setReadOnly(true);
            description.setReadOnly(true);
            priority.setReadOnly(true);
            due.setReadOnly(true);
            assignee.setReadOnly(true);
            getFooter().getElement().getChildren().forEach(e -> e.getComponent().ifPresent(TaskDialog::disableActions));
        }
    }

    /** Disables every button that would change the task; closing and going back stay. */
    private static void disableActions(com.vaadin.flow.component.Component component) {
        if (component instanceof Button button) {
            if (!List.of("Close", "Cancel", "Back").contains(button.getText() == null ? "" : button.getText().trim())) {
                button.setEnabled(false);
            }

            return;
        }

        component.getChildren().forEach(TaskDialog::disableActions);
    }

    // ------------------------------------------------------------------ parts

    private Div statusLine(CaseTaskEntity t) {
        Div line = new Div(statusBadge(t.getStatus()), priorityBadge(t.getPriority()));

        if (t.isOverdue(Instant.now())) {
            line.add(Badges.of("Overdue", Tone.ERROR));
        }

        if (t.getScope() == TaskScope.TEAM) {
            line.add(Badges.of("Team: " + t.getAssignedTeam(), Tone.INFO));
        }

        if (t.getStatus() == TaskStatus.BLOCKED) {
            Div blocked = new Div(new Span("This task is blocked. A blocked task cannot be acted on, so it is not counted as overdue."));
            blocked.getStyle().set("margin-top", "0.3rem").set("color", "var(--lumo-secondary-text-color)");
            line.add(blocked);
        }

        Span meta = new Span("  Created by " + t.getCreatedByName() + " " + UiFormat.dateTime(t.getCreatedAt())
                + (t.getCompletedAt() == null ? "" : "; closed " + UiFormat.dateTime(t.getCompletedAt())));
        meta.getStyle().set("color", "var(--lumo-secondary-text-color)");
        line.add(meta);

        if (t.getCompletionNotes() != null) {
            Div notes = new Div(new Span("Notes: " + t.getCompletionNotes()));
            notes.getStyle().set("margin-top", "0.3rem");
            line.add(notes);
        }

        return line;
    }

    private Div historySection(Long taskId) {
        Div section = new Div();
        H4 heading = new H4("History");
        heading.getStyle().set("margin", "0.5rem 0 0.25rem 0");

        Grid<CaseTaskEventEntity> grid = new Grid<>(CaseTaskEventEntity.class, false);
        grid.addThemeVariants(GridVariant.LUMO_COMPACT, GridVariant.LUMO_NO_BORDER);
        grid.addColumn(e -> UiFormat.dateTime(e.getCreatedAt())).setHeader("When").setAutoWidth(true);
        grid.addColumn(e -> e.getActor()).setHeader("Who").setAutoWidth(true);
        grid.addColumn(e -> e.getEventType().replace('_', ' ').toLowerCase()).setHeader("What").setAutoWidth(true);
        grid.addColumn(e -> (e.getOldValue() == null ? "" : e.getOldValue() + " → ") + UiFormat.orDash(e.getNewValue()).replace("—", ""))
                .setHeader("Change").setFlexGrow(1);
        grid.addColumn(e -> e.getNote() == null ? "" : e.getNote()).setHeader("Note").setFlexGrow(1);
        grid.setItems(tasks.history(taskId));
        grid.setAllRowsVisible(true);

        section.add(heading, grid);
        return section;
    }

    private HorizontalLayout footer(boolean isNew, Origin origin) {
        HorizontalLayout layout = new HorizontalLayout();
        layout.setSpacing(true);

        boolean mayWork = currentUser.canEdit() || currentUser.isBms();

        if (isNew) {
            Button create = new Button("Create task", event -> create(origin));
            create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
            create.setEnabled(mayWork);
            layout.add(create);
        } else if (mayWork) {
            TaskStatus status = task.getStatus();

            if (status.isActive()) {
                Button save = new Button("Save changes", event -> save());
                save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
                layout.add(save);

                if (task.getAssigneeUserId() == null) {
                    Button claim = new Button("Claim", event -> run(() -> tasks.claim(task.getId(), task.getVersion()), "Task claimed."));
                    claim.setId("task-claim");
                    claim.addThemeVariants(ButtonVariant.LUMO_SUCCESS);
                    layout.add(claim);
                } else if (currentUser.isAdmin() || currentUser.getActorId().equals(task.getAssigneeUserId())) {
                    Button release = new Button("Release", event -> run(() -> tasks.unclaim(task.getId(), task.getVersion()), "Task released."));
                    release.setId("task-release");
                    layout.add(release);
                }

                if (status != TaskStatus.IN_PROGRESS) {
                    layout.add(statusButton("Start", TaskStatus.IN_PROGRESS, false, null));
                }

                if (status != TaskStatus.BLOCKED) {
                    layout.add(statusButton("Block…", TaskStatus.BLOCKED, true, "Blocked by"));
                }

                Button complete = statusButton("Complete…", TaskStatus.COMPLETED, true, "Completion notes (optional)");
                complete.addThemeVariants(ButtonVariant.LUMO_SUCCESS);
                layout.add(complete);

                Button cancel = statusButton("Cancel task…", TaskStatus.CANCELED, true, "Reason for cancelling");
                cancel.addThemeVariants(ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_TERTIARY);
                layout.add(cancel);
            } else {
                layout.add(statusButton("Reopen…", TaskStatus.OPEN, true, "Why is it being reopened?"));
            }
        }

        layout.add(new Button("Close", event -> close()));

        return layout;
    }

    private Button statusButton(String label, TaskStatus target, boolean askNote, String noteLabel) {
        return new Button(label, event -> {
            if (!askNote) {
                change(target, null);
                return;
            }

            Dialog ask = new Dialog();
            ask.setHeaderTitle(label.replace("…", ""));
            ask.setWidth("460px");
            TextArea note = new TextArea(noteLabel);
            note.setWidthFull();
            note.setMinHeight("90px");
            Button ok = new Button("Confirm", e -> {
                ask.close();
                change(target, note.getValue());
            });
            ok.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
            ask.add(note);
            ask.getFooter().add(new Button("Back", e -> ask.close()), ok);
            ask.open();
        });
    }

    // ------------------------------------------------------------------ actions

    private void create(Origin origin) {
        run(() -> tasks.create(new NewTask(
                        title.getValue(), description.getValue(), origin.caseId(),
                        assignee.getValue() == null ? null : assignee.getValue().getSubject(),
                        dueInstant(), priority.getValue(), origin.issueId(),
                        origin.source() == null ? TaskSource.MANUAL : origin.source(), origin.sourceRef(),
                        scope.getValue(), team.getValue())),
                "Task created.");
    }

    private void save() {
        run(() -> {
            CaseTaskEntity current = tasks.update(task.getId(), task.getVersion(),
                    new TaskEdit(title.getValue(), description.getValue(), priority.getValue(), dueInstant()));

            String wanted = assignee.getValue() == null ? null : assignee.getValue().getSubject();

            if (!java.util.Objects.equals(wanted, current.getAssigneeUserId())) {
                tasks.assign(current.getId(), current.getVersion(), wanted, null);
            }
        }, "Task saved.");
    }

    private void change(TaskStatus target, String note) {
        run(() -> tasks.changeStatus(task.getId(), task.getVersion(), target, note), "Task updated.");
    }

    private void run(Runnable action, String success) {
        try {
            action.run();
            UiFormat.success(success);
            onChange.run();
            close();
        } catch (InvalidWorkflowTransitionException | IllegalArgumentException ex) {
            UiFormat.error(ex.getMessage());
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not authorized to do that.");
        }
    }

    private Instant dueInstant() {
        return due.getValue() == null ? null : due.getValue().atZone(ZoneId.systemDefault()).toInstant();
    }

    // ------------------------------------------------------------------ shared badges

    public static Span statusBadge(TaskStatus status) {
        return switch (status) {
            case OPEN -> Badges.of("Open", Tone.NEUTRAL);
            case IN_PROGRESS -> Badges.of("In progress", Tone.INFO);
            case BLOCKED -> Badges.of("Blocked", Tone.WARNING);
            case COMPLETED -> Badges.of("Completed", Tone.SUCCESS);
            case CANCELED -> Badges.of("Canceled", Tone.NEUTRAL);
        };
    }

    public static Span priorityBadge(TaskPriority priority) {
        return switch (priority) {
            case LOW -> Badges.of("Low", Tone.NEUTRAL);
            case NORMAL -> Badges.of("Normal", Tone.NEUTRAL);
            case HIGH -> Badges.of("High", Tone.WARNING);
            case URGENT -> Badges.of("Urgent", Tone.ERROR);
        };
    }
}
