package com.bms.processing.views;

import com.bms.processing.components.TaskDialog;
import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.NotificationState;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.model.TaskSource;
import com.bms.processing.navigation.DeepLink;
import com.bms.processing.navigation.DeepLinkNavigator;
import com.bms.processing.navigation.DeepLinks;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.UserDirectoryService;
import com.bms.processing.service.notification.NotificationPreferenceService;
import com.bms.processing.service.notification.NotificationQueryService;
import com.bms.processing.service.notification.NotificationQueryService.Filter;
import com.bms.processing.service.notification.NotificationQueryService.Item;
import com.bms.processing.service.notification.NotificationQueryService.StateView;
import com.bms.processing.service.task.TaskService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;

import java.time.Clock;
import java.util.List;

/**
 * Notifications (Management menu): everything addressed to the signed-in person, with read and acknowledgement state. The class keeps its
 * Phase 2 name. It is not the administration page, which is Alerts. Notifications carry only generic text and ids; clicking one (or Open)
 * takes you to what it is about through {@link DeepLinkNavigator}, the same navigation the bell and Tasks use, where the normal
 * permissions apply. Reading and acknowledging go through {@link NotificationQueryService}, which only ever touches the caller's own rows.
 *
 * 10202026 The page is called Notifications (menu, tab and heading alike). A click opens the target and marks the notification read; it
 * never acknowledges, dismisses or resolves anything, and never completes a task or changes a case.
 */
@PageTitle("Notifications")
@PermitAll
@Route(value = "notifications", layout = MainLayout.class)
public class NotificationCenterView extends VerticalLayout {

    private enum View {
        ALL("All"), UNREAD("Unread"), NEEDS_ACK("Needs acknowledgment");

        final String label;

        View(String label) {
            this.label = label;
        }
    }

    private static final String ALL_CATEGORIES = "All categories";
    private static final String ACTIONS_KEY = "actions";

    private final NotificationQueryService notifications;
    private final NotificationPreferenceService preferences;
    private final TaskService tasks;
    private final UserDirectoryService directory;
    private final CurrentUserService currentUser;
    private final DeepLinkNavigator navigator;
    private final Clock clock;

    private final Select<View> view = new Select<>();
    private final Select<Object> category = new Select<>();
    private final Select<StateView> status = new Select<>();
    private final Select<NotificationSeverity> severity = new Select<>();
    private final Grid<Item> grid = new Grid<>(Item.class, false);
    private final Span summary = new Span();

    public NotificationCenterView(
            NotificationQueryService notifications,
            NotificationPreferenceService preferences,
            TaskService tasks,
            UserDirectoryService directory,
            CurrentUserService currentUser,
            DeepLinkNavigator navigator,
            Clock clock
    ) {
        this.notifications = notifications;
        this.preferences = preferences;
        this.tasks = tasks;
        this.directory = directory;
        this.currentUser = currentUser;
        this.navigator = navigator;
        this.clock = clock;

        setSizeFull();
        setPadding(true);

        view.setLabel("Show");
        view.setItems(View.values());
        view.setItemLabelGenerator(v -> v.label);
        view.setValue(View.ALL);
        view.setId("notification-view");
        view.addValueChangeListener(e -> reload());

        category.setLabel("Category");
        category.setItems(categoryItems());
        category.setItemLabelGenerator(o -> o instanceof NotificationCategory c ? c.label() : String.valueOf(o));
        category.setValue(ALL_CATEGORIES);
        category.setWidth("20rem");
        category.addValueChangeListener(e -> reload());

        severity.setLabel("Severity");
        severity.setItems(NotificationSeverity.values());
        severity.setEmptySelectionAllowed(true);
        severity.setEmptySelectionCaption("Any");
        severity.setItemLabelGenerator(s -> s == null ? "Any" : s.label() + " and above");
        severity.setId("notification-severity");
        severity.addValueChangeListener(e -> reload());

        status.setLabel("Status");
        status.setItems(StateView.values());
        status.setItemLabelGenerator(s -> switch (s) {
            case ACTIVE -> "Active";
            case RESOLVED -> "Resolved (history)";
            case DISMISSED -> "Dismissed by me";
            case ALL -> "All";
        });
        status.setValue(StateView.ACTIVE);
        status.setId("notification-status");
        status.addValueChangeListener(e -> reload());

        Button markAll = new Button("Mark all read", e -> {
            int changed = notifications.markAllRead();
            UiFormat.success(changed == 0 ? "Nothing to mark." : changed + " marked read.");
            reload();
        });
        markAll.setId("notification-mark-all");

        Button prefs = new Button("Preferences…", e -> openPreferences());
        prefs.setId("notification-preferences");

        Button refresh = new Button("Refresh", e -> reload());

        HorizontalLayout filters = new HorizontalLayout(status, view, severity, category, markAll, prefs, refresh);
        filters.setDefaultVerticalComponentAlignment(FlexComponent.Alignment.END);
        filters.setWrap(true);

        configureGrid();

        // 10192026 the explanation that sat under the title is the help beside it
        add(com.bms.processing.components.ui.PageHeader.of("Notifications")
                .help("Notifications addressed to you. They never contain patient details: click one to open the patient, order, issue or study it is about. "
                        + "High and critical items ask to be acknowledged; an unacknowledged one is escalated to others after a while. "
                        + "A notification leaves this list when the situation it reported ends; it stays under Resolved as history. "
                        + "Dismissing one hides it for you only."), filters, summary, grid);
        expand(grid);
        reload();
    }

    private static List<Object> categoryItems() {
        List<Object> items = new java.util.ArrayList<>();
        items.add(ALL_CATEGORIES);
        items.addAll(List.of(NotificationCategory.values()));

        return items;
    }

    private void configureGrid() {
        grid.setSizeFull();
        grid.setId("notification-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        grid.setAllRowsVisible(false);

        grid.addComponentColumn(item -> {
            Span s = new Span(item.notification().getTitle());
            s.getStyle().set("font-weight", item.unread() ? "700" : "400").set("display", "block");
            Span body = new Span(item.notification().getBody() == null ? "" : item.notification().getBody());
            body.getStyle().set("color", "var(--lumo-secondary-text-color)").set("font-size", "var(--lumo-font-size-s)").set("display", "block");

            Div cell = new Div(s, body);
            cell.addClassName("notification-cell");
            cell.getElement().setAttribute("data-notification-id", String.valueOf(item.notification().getId()));

            return cell;
        }).setHeader("Notification").setFlexGrow(3);

        grid.addComponentColumn(item -> Badges.severity(item.notification().getSeverity())).setHeader("Severity").setAutoWidth(true)
                .setKey("severity")
                .setComparator((a, b) -> Integer.compare(a.notification().getSeverity().ordinal(), b.notification().getSeverity().ordinal()));
        grid.addColumn(item -> item.notification().getCategory().label()).setHeader("Category").setAutoWidth(true);
        grid.addColumn(item -> UiFormat.ago(item.deliveredAt(), clock.instant())).setHeader("Received").setAutoWidth(true);
        grid.addComponentColumn(this::state).setHeader("State").setAutoWidth(true);
        grid.addComponentColumn(this::actions).setHeader("").setAutoWidth(true).setFlexGrow(0).setKey(ACTIONS_KEY);

        // 10202026 a click on the row opens what it is about; the buttons in the last column keep their own meaning
        grid.addItemClickListener(e -> {
            if (e.getColumn() != null && ACTIONS_KEY.equals(e.getColumn().getKey())) {
                return;
            }

            open(e.getItem());
        });
    }

    private Div state(Item item) {
        Div box = new Div();
        box.getStyle().set("display", "flex").set("gap", "0.25rem").set("flex-wrap", "wrap");

        if (item.state() == NotificationState.RESOLVED) {
            String why = ResolutionReason.labelOf(item.notification().getResolvedReason());
            box.add(Badges.of("Resolved", Tone.SUCCESS, why.isEmpty() ? "The situation this reported has ended." : why + "."));

            return box;
        }

        if (item.state() == NotificationState.DISMISSED) {
            box.add(Badges.of("Dismissed", Tone.NEUTRAL, "You hid this. It is still active for everybody else."));

            return box;
        }

        if (item.acknowledgedAt() != null) {
            box.add(Badges.of("Acknowledged", Tone.SUCCESS));
        } else if (item.needsAcknowledgment()) {
            box.add(Badges.of("Needs acknowledgment", Tone.WARNING));
        }

        if (item.unread()) {
            box.add(Badges.of("Unread", Tone.INFO));
        }

        if (item.escalated()) {
            box.add(Badges.of("Escalated to you", Tone.ERROR, "Nobody acknowledged this in time, so it was passed on to you."));
        }

        return box;
    }

    private HorizontalLayout actions(Item item) {
        HorizontalLayout row = new HorizontalLayout();
        row.setSpacing(true);
        NotificationEntity n = item.notification();

        if (DeepLinks.forNotification(n).isNavigable()) {
            Button open = new Button("Open", e -> open(item));
            open.addThemeVariants(ButtonVariant.LUMO_SMALL);
            open.addClassName("notification-open");
            row.add(open);
        }

        if (item.state() == NotificationState.DISMISSED) {
            Button restore = new Button("Restore", e -> {
                notifications.restore(item.id());
                reload();
            });
            restore.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            restore.addClassName("notification-restore");
            row.add(restore);
        } else if (item.state() == NotificationState.ACTIVE) {
            Button dismiss = new Button("Dismiss", e -> {
                notifications.dismiss(item.id());
                reload();
            });
            dismiss.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            dismiss.addClassName("notification-dismiss");
            row.add(dismiss);
        }

        if (item.needsAcknowledgment()) {
            Button ack = new Button("Acknowledge", e -> {
                notifications.acknowledge(item.id());
                reload();
            });
            ack.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_PRIMARY);
            ack.addClassName("notification-ack");
            row.add(ack);
        } else if (item.unread()) {
            Button read = new Button("Mark read", e -> {
                notifications.markRead(item.id());
                reload();
            });
            read.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            row.add(read);
        }

        if (currentUser.canEdit()) {
            Button task = new Button("Create task", e -> TaskDialog.forNew(
                    new TaskDialog.Origin(n.getCaseRecordId(), null, null, TaskSource.NOTIFICATION, "notification:" + n.getId(), n.getTitle()),
                    tasks, directory, currentUser, this::reload).open());
            task.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            row.add(task);
        }

        return row;
    }

    /** Opens what the notification is about. Marking it read is the only change; acknowledging and dismissing stay separate, explicit buttons. */
    private void open(Item item) {
        DeepLink link = DeepLinks.forNotification(item.notification());

        if (!link.isNavigable()) {
            UiFormat.error("There is nothing to open for this notification.");

            return;
        }

        try {
            notifications.markRead(item.id());
        } catch (RuntimeException ex) {
            // reading state must never stop the link
        }

        navigator.open(link, this::reload);
        reload();
    }

    private void reload() {
        NotificationCategory selected = category.getValue() instanceof NotificationCategory c ? c : null;
        View v = view.getValue() == null ? View.ALL : view.getValue();
        Filter filter = new Filter(v == View.UNREAD, v == View.NEEDS_ACK, selected, severity.getValue(), null, status.getValue());

        List<Item> items;

        try {
            items = notifications.list(filter);
        } catch (RuntimeException ex) {
            // the page must open even when the list cannot be read: say so and offer Refresh, never a failed navigation
            grid.setItems(List.of());
            summary.setText("The notifications could not be loaded just now. Use Refresh to try again.");
            summary.getStyle().set("color", "var(--prism-text-muted, var(--lumo-secondary-text-color))");
            summary.getElement().setAttribute("role", "status");

            return;
        }

        grid.setItems(items);

        long unread = items.stream().filter(Item::unread).count();
        long needing = items.stream().filter(Item::needsAcknowledgment).count();
        summary.setText(items.size() + " shown · " + unread + " unread · " + needing + " waiting for acknowledgment");
        summary.getStyle().set("color", "var(--prism-text-muted, var(--lumo-secondary-text-color))");
        summary.setId("notification-summary");
    }

    private void openPreferences() {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Notification preferences");
        dialog.setWidth("640px");
        dialog.setMaxWidth("96vw");

        Span note = new Span("Choose what you see in the app and what is also emailed to you. Emails contain no patient information. "
                + "Critical notifications always appear in the app.");
        note.getStyle().set("color", "var(--lumo-secondary-text-color)");

        VerticalLayout rows = new VerticalLayout();
        rows.setPadding(false);
        rows.setSpacing(false);

        for (NotificationPreferenceService.Preference p : preferences.mine()) {
            Checkbox inApp = new Checkbox("In app", p.inApp());
            Checkbox email = new Checkbox("Email", p.email());
            Span name = new Span(p.category().label());
            name.setWidth("18rem");

            HorizontalLayout row = new HorizontalLayout(name, inApp, email);
            row.setAlignItems(FlexComponent.Alignment.CENTER);
            row.addClassName("notification-pref-row");
            row.getElement().setAttribute("data-category", p.category().name());
            rows.add(row);

            inApp.addValueChangeListener(e -> preferences.save(p.category(), inApp.getValue(), email.getValue()));
            email.addValueChangeListener(e -> preferences.save(p.category(), inApp.getValue(), email.getValue()));
        }

        Button close = new Button("Close", e -> {
            dialog.close();
            reload();
        });
        close.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(new VerticalLayout(note, rows));
        dialog.getFooter().add(close);
        dialog.open();
    }
}
