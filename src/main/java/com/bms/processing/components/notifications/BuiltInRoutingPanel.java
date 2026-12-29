package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.EscalationRuleEntity;
import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.model.EscalationChannel;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.UserDirectoryService;
import com.bms.processing.service.notification.DefaultRoutes;
import com.bms.processing.service.notification.NotificationAdminService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.details.Details;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextField;
import org.springframework.security.access.AccessDeniedException;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * 10202026 The routes and escalation rules that used to have a page of their own (Notification Routing), now part of Alerts > Delivery: who
 * is told about each kind of notification when no automation rule says otherwise, and who is told when a notification stays unacknowledged.
 * Nothing about how they work changed, only where they are administered: the same service (and so the same checks) behind the same actions.
 * Automation rules ADD people to a notification; a route decides who it goes to by default.
 */
public class BuiltInRoutingPanel extends Div {

    private final NotificationAdminService service;
    private final UserDirectoryService directory;
    private final CurrentUserService currentUser;

    private final Grid<NotificationRouteEntity> routes = new Grid<>(NotificationRouteEntity.class, false);
    private final Grid<EscalationRuleEntity> rules = new Grid<>(EscalationRuleEntity.class, false);

    public BuiltInRoutingPanel(NotificationAdminService service, UserDirectoryService directory, CurrentUserService currentUser) {
        this.service = service;
        this.directory = directory;
        this.currentUser = currentUser;

        setId("nc-builtin-routing");

        add(routingPanel(), escalationPanel());
    }

    // ------------------------------------------------------------------ routing

    private Div routingPanel() {
        Span intro = new Span("Routes decide who receives each kind of notification. A category without any route uses the built-in default shown below. "
                + "To tell additional people about an event, create an automation rule instead.");
        intro.addClassName("nc-muted");

        routes.setId("routes-grid");
        routes.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        routes.setAllRowsVisible(true);
        routes.addColumn(r -> r.getCategory().label()).setHeader("Category").setAutoWidth(true);
        routes.addColumn(r -> target(r.getTargetType(), r.getTargetValue())).setHeader("Goes to").setAutoWidth(true);
        routes.addColumn(r -> r.getSiteName() == null ? "All sites" : r.getSiteName()).setHeader("Site").setAutoWidth(true);
        routes.addColumn(r -> r.getMinSeverity() == null || r.getMinSeverity() == NotificationSeverity.INFO ? "Any" : r.getMinSeverity().label() + " and above")
                .setHeader("From severity").setAutoWidth(true);
        routes.addComponentColumn(r -> r.isEnabled() ? Badges.of("On", Tone.SUCCESS) : Badges.of("Off", Tone.NEUTRAL)).setHeader("State").setAutoWidth(true);
        routes.addComponentColumn(r -> {
            Button delete = new Button("Remove", e -> guarded(() -> {
                service.deleteRoute(r.getId());
                loadRoutes();
            }));
            delete.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_TERTIARY);
            delete.addClassName("route-remove");

            return delete;
        }).setHeader("").setAutoWidth(true).setFlexGrow(0);

        Button add = new Button("Add route", e -> openRouteForm());
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        add.setId("route-add");

        Div defaults = new Div();

        for (NotificationCategory c : NotificationCategory.values()) {
            List<DefaultRoutes.Target> targets = DefaultRoutes.forCategory(c);
            String text = targets.isEmpty() ? "only the person it is addressed to"
                    : targets.stream().map(t -> target(t.type(), t.value())).collect(java.util.stream.Collectors.joining(", "));
            Div line = new Div(new Span(c.label() + ": " + text));
            line.getStyle().set("font-size", "var(--lumo-font-size-s)");
            defaults.add(line);
        }

        Details details = new Details("Built-in defaults", defaults);

        loadRoutes();

        Div panel = new Div(new H3("Routes"), intro, new Div(add), routes, details);
        panel.setId("nc-routes-panel");

        return panel;
    }

    private void loadRoutes() {
        guarded(() -> routes.setItems(service.routes()));
    }

    private void openRouteForm() {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Add notification route");
        dialog.setWidth("560px");

        Select<NotificationCategory> category = new Select<>();
        category.setLabel("Category");
        category.setItems(NotificationCategory.values());
        category.setItemLabelGenerator(NotificationCategory::label);

        Select<RouteTargetType> type = new Select<>();
        type.setLabel("Goes to");
        type.setItems(RouteTargetType.values());
        type.setItemLabelGenerator(t -> target(t, null));
        type.setValue(RouteTargetType.ROLE);

        TextField value = new TextField("Role or group name");
        ComboBox<AppUserEntity> person = new ComboBox<>("Person");
        person.setItems(directory.findActive());
        person.setItemLabelGenerator(AppUserEntity::label);
        person.setVisible(false);

        type.addValueChangeListener(e -> {
            RouteTargetType t = e.getValue();
            value.setVisible(t == RouteTargetType.ROLE || t == RouteTargetType.GROUP);
            person.setVisible(t == RouteTargetType.USER);
        });

        TextField site = new TextField("Only for site (optional)");
        Select<NotificationSeverity> severity = new Select<>();
        severity.setLabel("From severity");
        severity.setItems(NotificationSeverity.values());
        severity.setEmptySelectionAllowed(true);
        severity.setEmptySelectionCaption("Any");
        severity.setItemLabelGenerator(s -> s == null ? "Any" : s.label());

        FormLayout form = new FormLayout(category, type, value, person, site, severity);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1));

        Button save = new Button("Save", e -> guarded(() -> {
            NotificationRouteEntity r = new NotificationRouteEntity();
            r.setCategory(category.getValue());
            r.setTargetType(type.getValue());
            r.setTargetValue(type.getValue() == RouteTargetType.USER && person.getValue() != null ? person.getValue().getSubject() : value.getValue());
            r.setSiteName(site.getValue());
            r.setMinSeverity(severity.getValue());
            r.setEnabled(true);
            service.saveRoute(r);
            dialog.close();
            loadRoutes();
            UiFormat.success("Route saved.");
        }));
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        save.setId("route-save");

        dialog.add(form);
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), save);
        dialog.open();
    }

    // ------------------------------------------------------------------ escalation

    private Div escalationPanel() {
        Div panel = new Div();
        panel.setId("nc-escalation-panel");
        panel.add(new H3("Escalation rules"));

        if (!currentUser.isSystemAdmin()) {
            Span note = new Span("Escalation rules are managed by system administrators. An automation rule can also escalate its own notifications.");
            note.addClassName("nc-muted");
            panel.add(note);

            return panel;
        }

        Span intro = new Span("When a notification of the chosen category and severity is still not acknowledged after the delay, "
                + "the people named here are told as well. Each rule fires at most once per notification and stops when anyone acknowledges it.");
        intro.addClassName("nc-muted");

        rules.setId("rules-grid");
        rules.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        rules.setAllRowsVisible(true);
        rules.addColumn(EscalationRuleEntity::getName).setHeader("Name").setAutoWidth(true);
        rules.addColumn(r -> r.getCategory().label()).setHeader("Category").setAutoWidth(true);
        rules.addColumn(r -> r.getMinSeverity().label() + " and above").setHeader("Severity").setAutoWidth(true);
        rules.addColumn(r -> UiFormat.duration(java.time.Duration.ofMinutes(r.getAfterMinutes()))).setHeader("After").setAutoWidth(true);
        rules.addColumn(r -> target(r.getTargetType(), r.getTargetValue())).setHeader("Escalate to").setAutoWidth(true);
        rules.addColumn(r -> r.getChannel().name()).setHeader("Channel").setAutoWidth(true);
        rules.addComponentColumn(r -> r.isEnabled() ? Badges.of("On", Tone.SUCCESS) : Badges.of("Off", Tone.NEUTRAL)).setHeader("State").setAutoWidth(true);
        rules.addComponentColumn(r -> {
            Button delete = new Button("Remove", e -> guarded(() -> {
                service.deleteEscalationRule(r.getId());
                loadRules();
            }));
            delete.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_TERTIARY);
            delete.addClassName("escalation-remove");

            return delete;
        }).setHeader("").setAutoWidth(true).setFlexGrow(0);

        Button add = new Button("Add escalation rule", e -> openRuleForm());
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        add.setId("rule-add");

        loadRules();
        panel.add(intro, new Div(add), rules);

        return panel;
    }

    private void loadRules() {
        guarded(() -> rules.setItems(service.escalationRules()));
    }

    private void openRuleForm() {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Add escalation rule");
        dialog.setWidth("560px");

        TextField name = new TextField("Name");
        Select<NotificationCategory> category = new Select<>();
        category.setLabel("Category");
        category.setItems(NotificationCategory.values());
        category.setItemLabelGenerator(NotificationCategory::label);

        Select<NotificationSeverity> severity = new Select<>();
        severity.setLabel("Severity and above");
        severity.setItems(NotificationSeverity.values());
        severity.setItemLabelGenerator(NotificationSeverity::label);
        severity.setValue(NotificationSeverity.HIGH);

        IntegerField minutes = new IntegerField("Escalate after (minutes)");
        minutes.setValue(60);
        minutes.setMin(1);
        minutes.setStepButtonsVisible(true);

        Select<RouteTargetType> type = new Select<>();
        type.setLabel("Escalate to");
        type.setItems(RouteTargetType.values());
        type.setItemLabelGenerator(t -> target(t, null));
        type.setValue(RouteTargetType.ROLE);

        TextField value = new TextField("Role or group name");
        value.setValue("SYSTEM_ADMIN");

        Select<EscalationChannel> channel = new Select<>();
        channel.setLabel("Channel");
        channel.setItems(EscalationChannel.values());
        channel.setValue(EscalationChannel.IN_APP);

        Checkbox enabled = new Checkbox("Enabled", true);

        FormLayout form = new FormLayout(name, category, severity, minutes, type, value, channel, enabled);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1));

        Button save = new Button("Save", e -> guarded(() -> {
            EscalationRuleEntity r = new EscalationRuleEntity();
            r.setName(name.getValue());
            r.setCategory(category.getValue());
            r.setMinSeverity(severity.getValue());
            r.setAfterMinutes(minutes.getValue() == null ? 0 : minutes.getValue());
            r.setTargetType(type.getValue());
            r.setTargetValue(value.getValue());
            r.setChannel(channel.getValue());
            r.setEnabled(enabled.getValue());
            service.saveEscalationRule(r);
            dialog.close();
            loadRules();
            UiFormat.success("Rule saved.");
        }));
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        save.setId("rule-save");

        dialog.add(form);
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), save);
        dialog.open();
    }

    // ------------------------------------------------------------------ helpers

    private static String target(RouteTargetType type, String value) {
        Map<RouteTargetType, String> names = new EnumMap<>(RouteTargetType.class);
        names.put(RouteTargetType.ROLE, "Role");
        names.put(RouteTargetType.GROUP, "Group");
        names.put(RouteTargetType.USER, "Person");
        names.put(RouteTargetType.CASE_OWNER, "The case owner");
        names.put(RouteTargetType.TASK_ASSIGNEE, "The task assignee");

        String name = names.get(type);

        return value == null || value.isBlank() ? name : name + " " + value;
    }

    /** Shows a refusal or a validation message instead of an error page. */
    private void guarded(Runnable action) {
        try {
            action.run();
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not allowed to do that.");
        } catch (IllegalArgumentException ex) {
            UiFormat.error(ex.getMessage());
        }
    }
}
