package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.model.OrderType;
import com.bms.processing.service.notification.automation.AutomationValidationException;
import com.bms.processing.service.notification.automation.NotificationRuleService;
import com.bms.processing.service.notification.automation.NotificationRuleService.Delivery;
import com.bms.processing.service.notification.automation.NotificationRuleService.Filter;
import com.bms.processing.service.notification.automation.NotificationRuleService.History;
import com.bms.processing.service.notification.automation.NotificationRuleService.Row;
import com.bms.processing.service.notification.automation.NotificationTemplateService;
import com.bms.processing.service.notification.automation.NotificationTrigger;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * The Automation Rules workspace: every rule with its event, who it tells, how, whether it is on and when it last fired, with search
 * and filters, and the actions create, edit, duplicate, switch on or off, see its history and delete. Creating and editing use the guided
 * editor; switching a rule on re-checks it in full and says in words what is wrong if it cannot be switched on.
 */
public class RulesPanel extends Div {

    private final NotificationRuleService service;
    private final NotificationTemplateService templates;
    private final NotificationDirectory directory;
    private final Clock clock;
    private final Runnable changed;

    private final TextField search = new TextField("Search");
    private final Select<Object> event = new Select<>();
    private final Select<String> status = new Select<>();
    private final Select<String> channel = new Select<>();
    private final Grid<Row> grid = new Grid<>(Row.class, false);
    private final Div empty = new Div();

    private static final String ALL_EVENTS = "All events";

    public RulesPanel(NotificationRuleService service, NotificationTemplateService templates, NotificationDirectory directory, Clock clock, Runnable changed) {
        this.service = service;
        this.templates = templates;
        this.directory = directory;
        this.clock = clock;
        this.changed = changed;

        addClassName("nc-card");

        search.setPlaceholder("Rule name, description or event");
        search.setClearButtonVisible(true);
        search.setValueChangeMode(ValueChangeMode.LAZY);
        search.setId("nc-rule-search");
        search.addValueChangeListener(e -> reload());

        List<Object> events = new ArrayList<>();
        events.add(ALL_EVENTS);
        events.addAll(Arrays.asList(NotificationTrigger.values()));
        event.setLabel("Event");
        event.setItems(events);
        event.setItemLabelGenerator(o -> o instanceof NotificationTrigger t ? t.label() : String.valueOf(o));
        event.setValue(ALL_EVENTS);
        event.setId("nc-rule-filter-event");
        event.addValueChangeListener(e -> reload());

        status.setLabel("Status");
        status.setItems("All", "On", "Off");
        status.setValue("All");
        status.setId("nc-rule-filter-status");
        status.addValueChangeListener(e -> reload());

        channel.setLabel("Delivery");
        channel.setItems("Any", "Email");
        channel.setValue("Any");
        channel.setId("nc-rule-filter-channel");
        channel.addValueChangeListener(e -> reload());

        Button create = new Button("Create rule", VaadinIcon.PLUS.create(), e -> openEditor(null));
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        create.setId("nc-create-rule");

        Div spacer = new Div();
        spacer.addClassName("nc-toolbar__spacer");

        Div toolbar = new Div(search, event, status, channel, spacer, create);
        toolbar.addClassName("nc-toolbar");

        grid.setId("nc-rule-grid");
        grid.addClassName("nc-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_NO_BORDER);
        grid.setAllRowsVisible(true);
        grid.addComponentColumn(this::ruleCell).setHeader("Rule").setFlexGrow(3).setAutoWidth(true).setKey("rule");
        grid.addComponentColumn(this::eventCell).setHeader("When").setFlexGrow(3).setAutoWidth(true);
        grid.addComponentColumn(r -> {
            Span who = new Span(directory.summarize(r.recipients(), 3));
            who.addClassName("nc-name");

            return new Div(who);
        }).setHeader("Who").setFlexGrow(3).setAutoWidth(true);
        grid.addComponentColumn(this::deliveryCell).setHeader("Delivery").setAutoWidth(true);
        grid.addComponentColumn(r -> r.rule().isEnabled() ? Badges.of("On", Tone.SUCCESS) : Badges.of("Off", Tone.NEUTRAL)).setHeader("Status").setAutoWidth(true);
        grid.addColumn(r -> r.rule().getLastTriggeredAt() == null ? "Never" : UiFormat.ago(r.rule().getLastTriggeredAt(), clock.instant()))
                .setHeader("Last triggered").setAutoWidth(true);
        grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFlexGrow(0);

        empty.addClassName("nc-empty");
        empty.setId("nc-rule-empty");

        add(toolbar, grid, empty);
        reload();
    }

    public final void reload() {
        Filter filter = new Filter(search.getValue(), event.getValue() instanceof NotificationTrigger t ? t : null,
                "All".equals(status.getValue()) ? null : "On".equals(status.getValue()), "Email".equals(channel.getValue()) ? Boolean.TRUE : null);
        List<Row> rows = service.list(filter);

        grid.setItems(rows);
        grid.setVisible(!rows.isEmpty());
        empty.setVisible(rows.isEmpty());
        empty.removeAll();

        boolean none = service.list(Filter.none()).isEmpty();
        Div title = new Div(new Span(none ? "No notification rules yet" : "No rules match"));
        title.getElement().getStyle().set("font-weight", "700");
        empty.add(title, new Span(none ? "A rule says: when this happens, tell these people, this way. Create the first one to get started."
                : "Change the search or the filters."));
    }

    // ------------------------------------------------------------------ cells

    private Div ruleCell(Row r) {
        Span n = new Span(r.rule().getName());
        n.addClassName("nc-name");
        Span d = new Span(r.rule().getDescription() == null ? "" : r.rule().getDescription());
        d.addClassName("nc-muted");

        return new Div(n, d);
    }

    private Div eventCell(Row r) {
        NotificationRuleEntity rule = r.rule();
        Span n = new Span(rule.getTrigger().label());
        n.addClassName("nc-name");

        List<String> filters = new ArrayList<>();

        if (!rule.sites().isEmpty()) {
            filters.add("Sites: " + String.join(", ", rule.sites()));
        }

        if (rule.getOrderType() != null) {
            filters.add(OrderType.valueOf(rule.getOrderType()).label() + " orders");
        }

        if (rule.getVendor() != null) {
            filters.add(rule.getVendor().charAt(0) + rule.getVendor().substring(1).toLowerCase() + " only");
        }

        if (rule.getApproachingHours() != null) {
            filters.add(rule.getApproachingHours() + " operating hours before");
        }

        Span f = new Span(filters.isEmpty() ? "Every site" : String.join(" · ", filters));
        f.addClassName("nc-muted");

        return new Div(n, f);
    }

    private Div deliveryCell(Row r) {
        Div chips = new Div();
        chips.addClassName("nc-chips");

        if (r.rule().isDeliverInApp()) {
            boolean own = r.rule().getInAppTitleOverride() != null || r.rule().getInAppMessageOverride() != null;

            chips.add(Badges.of("In app", Tone.INFO, own ? "Its own title and message" : r.inAppTemplateName() != null ? "In-app template: " + r.inAppTemplateName()
                    : "The text the event carries"));
        }

        if (r.rule().isDeliverEmail()) {
            boolean own = r.rule().getEmailSubjectOverride() != null || r.rule().getEmailBodyOverride() != null;

            chips.add(Badges.of("Email", Tone.INFO, own ? "Its own subject and message" + (r.templateName() == null ? "" : " (otherwise template: " + r.templateName() + ")")
                    : r.templateName() == null ? "No template chosen" : "Template: " + r.templateName()));
        }

        if (r.rule().getEscalateAfterMinutes() != null) {
            chips.add(Badges.of("Escalates", Tone.WARNING, "After " + r.rule().getEscalateAfterMinutes() + " minutes without acknowledgment"));
        }

        return chips;
    }

    private HorizontalLayout actions(Row r) {
        String name = r.rule().getName();
        HorizontalLayout row = new HorizontalLayout(
                TemplatesPanel.icon(VaadinIcon.EDIT, "Edit " + name, () -> openEditor(r)),
                TemplatesPanel.icon(VaadinIcon.COPY_O, "Duplicate " + name, () -> duplicate(r)),
                TemplatesPanel.icon(r.rule().isEnabled() ? VaadinIcon.POWER_OFF : VaadinIcon.PLAY, (r.rule().isEnabled() ? "Switch off " : "Switch on ") + name,
                        () -> toggle(r)),
                TemplatesPanel.icon(VaadinIcon.TIME_BACKWARD, "History of " + name, () -> openHistory(r)),
                TemplatesPanel.icon(VaadinIcon.TRASH, "Delete " + name, () -> delete(r)));
        row.setSpacing(false);

        return row;
    }

    // ------------------------------------------------------------------ actions

    private void openEditor(Row row) {
        directory.refresh();
        new RuleWizardDialog(service, templates, directory, row == null ? null : service.draftOf(row.rule().getId()).orElse(null), () -> {
            changed.run();
            reload();
        }).open();
    }

    private void duplicate(Row r) {
        service.duplicate(r.rule().getId());
        UiFormat.success("A copy was created. It is off until you switch it on.");
        changed.run();
        reload();
    }

    private void toggle(Row r) {
        try {
            service.setEnabled(r.rule().getId(), !r.rule().isEnabled());
            UiFormat.success(r.rule().isEnabled() ? "Rule switched off. Emails it had not yet sent were cancelled." : "Rule switched on.");
            changed.run();
            reload();
        } catch (AutomationValidationException ex) {
            Dialog dialog = new Dialog();
            dialog.setHeaderTitle("\"" + r.rule().getName() + "\" cannot be switched on yet");
            dialog.add(TemplateEditorDialog.problems(ex.problems()));
            dialog.getFooter().add(new Button("Close", e -> dialog.close()), new Button("Edit the rule", e -> {
                dialog.close();
                openEditor(r);
            }));
            dialog.open();
        }
    }

    private void delete(Row r) {
        ConfirmDialog confirm = new ConfirmDialog();
        confirm.setHeader("Delete \"" + r.rule().getName() + "\"?");
        confirm.setText("The rule stops at once and emails it had not yet sent are cancelled. Notifications it already produced stay in the history. "
                + "This cannot be undone. To keep the rule but stop it, switch it off instead.");
        confirm.setCancelable(true);
        confirm.setConfirmText("Delete rule");
        confirm.setConfirmButtonTheme("error primary");
        confirm.addConfirmListener(e -> {
            service.delete(r.rule().getId());
            UiFormat.success("Rule deleted.");
            changed.run();
            reload();
        });
        confirm.open();
    }

    private void openHistory(Row r) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("History of \"" + r.rule().getName() + "\"");
        dialog.setWidth("52rem");
        dialog.setMaxWidth("96vw");

        Delivery d = service.delivery(r.rule().getId());
        Div summary = new Div(new Span("Emails: " + d.queued() + " waiting, " + d.sent() + " sent, " + d.failed() + " failed, " + d.discarded() + " cancelled."));
        summary.addClassName("nc-note");
        summary.setId("nc-history-summary");

        Grid<History> hits = new Grid<>(History.class, false);
        hits.setId("nc-history-grid");
        hits.addClassName("nc-grid");
        hits.setHeight("14rem");
        hits.addColumn(h -> UiFormat.dateTime(h.at())).setHeader("When").setAutoWidth(true);
        hits.addColumn(h -> h.notificationState().isEmpty() ? "" : "ACTIVE".equals(h.notificationState()) ? "Active" : "Resolved").setHeader("Notification").setAutoWidth(true);
        hits.addColumn(h -> h.escalated() ? "Escalated" : "").setHeader("Escalation").setAutoWidth(true);
        hits.addColumn(h -> h.unreached() == 0 ? "" : h.unreached() + " could not be reached").setHeader("Recipients").setAutoWidth(true);
        hits.setItems(service.history(r.rule().getId(), 50));

        Grid<EmailOutboxEntity> emails = new Grid<>(EmailOutboxEntity.class, false);
        emails.setId("nc-history-emails");
        emails.addClassName("nc-grid");
        emails.setHeight("14rem");
        emails.addColumn(e -> UiFormat.dateTime(e.getCreatedAt())).setHeader("Queued").setAutoWidth(true);
        emails.addColumn(e -> e.getStatus().name().toLowerCase()).setHeader("Status").setAutoWidth(true);
        emails.addColumn(EmailOutboxEntity::getAttempts).setHeader("Attempts").setAutoWidth(true);
        emails.addColumn(e -> e.getLastErrorType() == null ? "" : e.getLastErrorType()).setHeader("Last problem").setAutoWidth(true);
        emails.setItems(service.emails(r.rule().getId(), 50));

        VerticalLayout body = new VerticalLayout(summary, new Span("Times the rule acted"), hits, new Span("Emails it queued (addresses are not shown)"), emails);
        body.setPadding(false);
        dialog.add(body);
        dialog.getFooter().add(new Button("Close", e -> dialog.close()));
        dialog.open();
    }
}
