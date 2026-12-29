package com.bms.processing.views.work;

import com.bms.processing.components.TaskDialog;
import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseTaskEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.TaskPriority;
import com.bms.processing.navigation.DeepLink;
import com.bms.processing.navigation.DeepLinkNavigator;
import com.bms.processing.navigation.DeepLinks;
import com.bms.processing.model.TaskStatus;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.UserDirectoryService;
import com.bms.processing.service.task.TaskService;
import com.bms.processing.service.task.TaskService.TaskFilter;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;

import java.time.Instant;
import java.time.ZoneId;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * One page for every slice of the same task records. The scope picks the slice: Mine, Team, All, Overdue or Completed. It
 * replaces My Tasks, Team Tasks and Overdue Tasks; their old addresses forward here with the matching {@code ?scope=}.
 */
@PageTitle("Tasks")
@PermitAll
@Route(value = "tasks", layout = MainLayout.class)
public class TasksView extends VerticalLayout implements BeforeEnterObserver {

    /** The slices of the task list, in the order they are offered. */
    public enum Scope {
        MINE("Mine"),
        TEAM("Team"),
        ALL("All"),
        OVERDUE("Overdue"),
        COMPLETED("Completed");

        final String label;

        Scope(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }

        /** The scope named by a query value such as {@code overdue}; Mine when absent or unknown. */
        public static Scope parse(String value) {
            if (value != null) {
                for (Scope s : values()) {
                    if (s.name().equals(value.trim().toUpperCase(Locale.ROOT))) {
                        return s;
                    }
                }
            }

            return MINE;
        }
    }

    private final TaskService tasks;
    private final UserDirectoryService directory;
    private final CaseRecordService caseRecordService;
    private final CurrentUserService currentUser;
    private final DeepLinkNavigator navigator;

    private final Select<Scope> scope = new Select<>();

    private final Grid<CaseTaskEntity> grid = new Grid<>(CaseTaskEntity.class, false);
    private final ComboBox<AppUserEntity> assignee = new ComboBox<>("Assignee");
    private final TextField site = new TextField("Site");
    private final Select<TaskPriority> priority = new Select<>();
    private final TextField search = new TextField("Search");
    private final DatePicker dueFrom = new DatePicker("Due from");
    private final DatePicker dueTo = new DatePicker("Due to");
    private Map<Long, CaseRecordEntity> caseById = new HashMap<>();

    public TasksView(
            TaskService tasks,
            UserDirectoryService directory,
            CaseRecordService caseRecordService,
            CurrentUserService currentUser,
            DeepLinkNavigator navigator
    ) {
        this.navigator = navigator;
        this.tasks = tasks;
        this.directory = directory;
        this.caseRecordService = caseRecordService;
        this.currentUser = currentUser;

        addClassName("prism-page");
        setSizeFull();
        setPadding(false);
        setSpacing(true);

        Button add = new Button("New task", event -> openNew());
        add.setId("tasks-new");
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        add.setEnabled(currentUser.canEdit() || currentUser.isBms());

        com.bms.processing.components.ui.PageHeader header = com.bms.processing.components.ui.PageHeader.of("Tasks").actions(add);

        scope.setId("tasks-scope");
        scope.setLabel("Show");
        scope.setItems(Scope.values());
        scope.setItemLabelGenerator(Scope::label);
        scope.setValue(Scope.MINE);
        // 10202026 no helper text under Show: it lifted that field above the other filters, so every filter is a bare label + input
        scope.addValueChangeListener(e -> reload());

        add(header, filterBar());

        configureGrid();
        add(grid);
        expand(grid);
        reload();
    }

    @Override
    public void beforeEnter(BeforeEnterEvent event) {
        event.getLocation().getQueryParameters().getParameters().getOrDefault("scope", List.of()).stream().findFirst()
                .ifPresent(value -> scope.setValue(Scope.parse(value)));
    }

    private HorizontalLayout filterBar() {
        assignee.setItems(directory.findActive());
        assignee.setItemLabelGenerator(AppUserEntity::label);
        assignee.setClearButtonVisible(true);
        assignee.setPlaceholder("Anyone");
        assignee.addValueChangeListener(e -> reload());

        site.setClearButtonVisible(true);
        site.setValueChangeMode(ValueChangeMode.LAZY);
        site.addValueChangeListener(e -> reload());

        priority.setLabel("Priority");
        priority.setItems(TaskPriority.values());
        priority.setEmptySelectionAllowed(true);
        priority.setEmptySelectionCaption("Any");
        priority.addValueChangeListener(e -> reload());

        dueFrom.addValueChangeListener(e -> reload());
        dueTo.addValueChangeListener(e -> reload());

        search.setValueChangeMode(ValueChangeMode.LAZY);
        search.setClearButtonVisible(true);
        search.addValueChangeListener(e -> reload());

        HorizontalLayout bar = new HorizontalLayout(scope, assignee, site, priority, dueFrom, dueTo, search);
        bar.setAlignItems(FlexComponent.Alignment.END);
        bar.setWidthFull();
        bar.addClassName("prism-filter-bar");
        bar.setId("tasks-filters");

        return bar;
    }

    private void configureGrid() {
        grid.setSizeFull();
        grid.setMinHeight("20rem");
        grid.addClassName("workflow-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);

        // a blocked task is visibly different (an edge and a quieter row) as well as labelled "Blocked"
        grid.setPartNameGenerator(t -> t.getStatus() == com.bms.processing.model.TaskStatus.BLOCKED ? "task-blocked" : null);
        grid.addClassName("tasks-clickable");

        grid.addComponentColumn(t -> {
            Span title = new Span(t.getTitle());
            title.addClassName("task-title");
            title.getElement().setAttribute("data-task-id", String.valueOf(t.getId()));

            return title;
        }).setHeader("Task").setWidth("14rem").setFlexGrow(2).setComparator((a, b) -> String.CASE_INSENSITIVE_ORDER.compare(a.getTitle(), b.getTitle()));
        grid.addColumn(t -> t.getCaseRecordId() == null || !caseById.containsKey(t.getCaseRecordId()) ? "—" : label(caseById.get(t.getCaseRecordId())))
                .setHeader("Case").setAutoWidth(true);
        grid.addColumn(t -> UiFormat.orDash(t.getSiteName())).setHeader("Site").setAutoWidth(true);
        grid.addComponentColumn(t -> TaskDialog.priorityBadge(t.getPriority())).setHeader("Priority").setAutoWidth(true)
                .setComparator((a, b) -> Integer.compare(a.getPriority().ordinal(), b.getPriority().ordinal()));
        grid.addComponentColumn(t -> {
            Div cell = new Div(TaskDialog.statusBadge(t.getStatus()));

            if (t.getStatus() == com.bms.processing.model.TaskStatus.BLOCKED) {
                cell.getElement().setAttribute("title", "Blocked: cannot be acted on, so it is not counted as overdue.");
            }

            return cell;
        }).setHeader("Status").setAutoWidth(true).setKey("status");
        grid.addComponentColumn(t -> t.getScope() == com.bms.processing.model.TaskScope.TEAM
                        ? Badges.of("Team: " + t.getAssignedTeam(), Tone.INFO)
                        : Badges.of("Individual", Tone.NEUTRAL))
                .setHeader("Scope").setAutoWidth(true).setKey("scope");
        grid.addColumn(t -> t.getAssigneeName() == null ? "Unassigned" : t.getAssigneeName()).setHeader("Assignee").setAutoWidth(true).setSortable(true);
        grid.addComponentColumn(this::claimButton).setHeader("").setAutoWidth(true).setKey("claim");
        grid.addComponentColumn(t -> {
            Div cell = new Div(new Span(t.getDueAt() == null ? "—" : UiFormat.dateTime(t.getDueAt())));

            if (t.isOverdue(Instant.now())) {
                cell.add(Badges.of("Overdue", Tone.ERROR));
            }

            return cell;
        }).setHeader("Due").setAutoWidth(true).setComparator((a, b) -> {
            Instant x = a.getDueAt() == null ? Instant.MAX : a.getDueAt();
            Instant y = b.getDueAt() == null ? Instant.MAX : b.getDueAt();
            return x.compareTo(y);
        });
        grid.addColumn(t -> UiFormat.dateTime(t.getCreatedAt())).setHeader("Created").setAutoWidth(true);

        grid.addComponentColumn(this::detailsButton).setHeader("").setAutoWidth(true).setFlexGrow(0).setKey("details");

        // 10202026 a click on a task opens what it is about (the patient on its Orders or Issues tab, the intake study ...) through the same
        // navigation as the notifications. A task about no patient, and the Details button, open the task itself. Nothing is changed by the click.
        grid.addItemClickListener(event -> {
            if (event.getColumn() != null && ("claim".equals(event.getColumn().getKey()) || "details".equals(event.getColumn().getKey()))) {
                return; // those columns hold their own buttons
            }

            openTarget(event.getItem());
        });
    }

    private void openTarget(CaseTaskEntity t) {
        DeepLink link = DeepLinks.forTask(t);

        if (link.isNavigable()) {
            navigator.open(link, this::reload);
        } else {
            openDetails(t);
        }
    }

    private void openDetails(CaseTaskEntity t) {
        CaseRecordEntity c = t.getCaseRecordId() == null ? null : caseById.get(t.getCaseRecordId());

        TaskDialog.forExisting(t, c == null ? null : label(c), tasks, directory, currentUser, this::reload).open();
    }

    private Component detailsButton(CaseTaskEntity t) {
        Button details = new Button("Details", e -> openDetails(t));
        details.addClassName("task-details");
        details.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
        details.setAriaLabel("Task details: " + t.getTitle());

        return details;
    }

    /** Claim an unheld task, or release one you hold. The service decides who may; the button only offers what could work. */
    private Component claimButton(CaseTaskEntity t) {
        boolean mayWork = currentUser.canEdit() || currentUser.isBms();

        if (!mayWork || !t.getStatus().isActive()) {
            return new Span();
        }

        if (t.getAssigneeUserId() == null) {
            Button claim = new Button("Claim", e -> act(() -> tasks.claim(t.getId(), t.getVersion()), "Task claimed."));
            claim.addClassName("task-claim");
            claim.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_SUCCESS);

            return claim;
        }

        if (currentUser.isAdmin() || currentUser.getActorId().equals(t.getAssigneeUserId())) {
            Button release = new Button("Release", e -> act(() -> tasks.unclaim(t.getId(), t.getVersion()), "Task released."));
            release.addClassName("task-release");
            release.addThemeVariants(ButtonVariant.LUMO_SMALL);

            return release;
        }

        return new Span();
    }

    private void act(Runnable action, String success) {
        try {
            action.run();
            UiFormat.success(success);
        } catch (com.bms.processing.service.InvalidWorkflowTransitionException ex) {
            UiFormat.error(ex.getMessage());
        } catch (org.springframework.security.access.AccessDeniedException ex) {
            UiFormat.error("You are not authorized to do that.");
        }

        reload();
    }

    private void openNew() {
        TaskDialog.forNew(TaskDialog.Origin.none(), tasks, directory, currentUser, this::reload).open();
    }

    private void reload() {
        caseById = new HashMap<>();

        for (CaseRecordEntity c : caseRecordService.findAll()) {
            caseById.put(c.getId(), c);
        }

        Scope selected = scope.getValue() == null ? Scope.MINE : scope.getValue();

        List<CaseTaskEntity> items = selected == Scope.MINE ? tasks.mine() : tasks.search(filter(selected));

        grid.setItems(items);
    }

    private TaskFilter filter(Scope selected) {
        var statuses = switch (selected) {
            case ALL -> EnumSet.noneOf(TaskStatus.class);
            case COMPLETED -> EnumSet.of(TaskStatus.COMPLETED);
            default -> EnumSet.of(TaskStatus.OPEN, TaskStatus.IN_PROGRESS, TaskStatus.BLOCKED);
        };

        ZoneId zone = ZoneId.systemDefault();

        // Team: tasks made for a team, those of the teams the person belongs to (an administrator sees every team's)
        com.bms.processing.model.TaskScope taskScope = selected == Scope.TEAM ? com.bms.processing.model.TaskScope.TEAM : null;
        java.util.Set<String> teams = null;

        if (selected == Scope.TEAM && !currentUser.isAdmin()) {
            teams = tasks.myTeams().isEmpty() ? java.util.Set.of("(no team)") : tasks.myTeams();
        }

        return new TaskFilter(
                assignee.getValue() == null ? null : assignee.getValue().getSubject(),
                false,
                site.getValue(),
                priority.getValue(),
                statuses,
                dueFrom.getValue() == null ? null : dueFrom.getValue().atStartOfDay(zone).toInstant(),
                dueTo.getValue() == null ? null : dueTo.getValue().plusDays(1).atStartOfDay(zone).toInstant().minusSeconds(1),
                selected == Scope.OVERDUE,
                null,
                search.getValue(),
                taskScope,
                teams);
    }

    private static String label(CaseRecordEntity c) {
        return (c.getPatientLastName() == null ? "?" : c.getPatientLastName())
                + (c.getPatientFirstName() == null || c.getPatientFirstName().isBlank() ? "" : ", " + c.getPatientFirstName());
    }
}
