package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.service.notification.automation.AutomationValidationException;
import com.bms.processing.service.notification.automation.NotificationTemplateService;
import com.bms.processing.service.notification.automation.NotificationTemplateService.Row;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;

import java.time.Clock;
import java.util.List;
import java.util.Locale;

/**
 * The Email Templates workspace: every reusable template (email or in-app, 10202026) with the rules that use it, search, a channel filter
 * and a status filter, and the actions create, edit, duplicate, switch on or off, and delete. Deleting a template that rules use asks which template the rules should move to,
 * and does both in one step, so no rule is ever left pointing at nothing.
 */
public class TemplatesPanel extends Div {

    private final NotificationTemplateService service;
    private final NotificationDirectory directory;
    private final String myEmail;
    private final Clock clock;
    private final Runnable changed;

    private final TextField search = new TextField("Search");
    private final Select<String> status = new Select<>();
    private final Select<String> channelFilter = new Select<>();
    private final Grid<Row> grid = new Grid<>(Row.class, false);
    private final Div empty = new Div();

    public TemplatesPanel(NotificationTemplateService service, NotificationDirectory directory, String myEmail, Clock clock, Runnable changed) {
        this.service = service;
        this.directory = directory;
        this.myEmail = myEmail;
        this.clock = clock;
        this.changed = changed;

        addClassName("nc-card");

        search.setPlaceholder("Name, subject or description");
        search.setClearButtonVisible(true);
        search.setValueChangeMode(ValueChangeMode.LAZY);
        search.setId("nc-template-search");
        search.addValueChangeListener(e -> reload());

        status.setLabel("Status");
        status.setItems("All", "On", "Off");
        status.setValue("All");
        status.addValueChangeListener(e -> reload());

        channelFilter.setLabel("Channel");
        channelFilter.setItems("All", "Email", "In-app");
        channelFilter.setValue("All");
        channelFilter.setId("nc-template-channel");
        channelFilter.addValueChangeListener(e -> reload());

        Button create = new Button("New email template", VaadinIcon.PLUS.create(), e -> open(null, TemplateChannel.EMAIL));
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        create.setId("nc-template-create");

        Button createInApp = new Button("New in-app template", VaadinIcon.PLUS.create(), e -> open(null, TemplateChannel.IN_APP));
        createInApp.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        createInApp.setId("nc-template-create-inapp");

        Div spacer = new Div();
        spacer.addClassName("nc-toolbar__spacer");

        Div toolbar = new Div(search, channelFilter, status, spacer, create, createInApp);
        toolbar.addClassName("nc-toolbar");

        grid.setId("nc-template-grid");
        grid.addClassName("nc-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_NO_BORDER);
        grid.setAllRowsVisible(true);
        grid.addComponentColumn(this::nameCell).setHeader("Template").setFlexGrow(3).setAutoWidth(true);
        grid.addColumn(r -> r.template().getSubject()).setHeader("Subject or title").setFlexGrow(3).setAutoWidth(true);
        grid.addComponentColumn(r -> r.rules() == 0 ? muted("Not used") : new Span(r.rules() + " rule" + (r.rules() == 1 ? "" : "s")
                + (r.enabledRules() > 0 ? " (" + r.enabledRules() + " on)" : ""))).setHeader("Used by").setAutoWidth(true);
        grid.addComponentColumn(r -> r.template().isActive() ? Badges.of("On", Tone.SUCCESS) : Badges.of("Off", Tone.NEUTRAL)).setHeader("Status").setAutoWidth(true);
        grid.addColumn(r -> UiFormat.ago(r.template().getUpdatedAt(), clock.instant())).setHeader("Changed").setAutoWidth(true);
        grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFlexGrow(0);

        empty.addClassName("nc-empty");
        empty.setId("nc-template-empty");

        add(toolbar, grid, empty);
        reload();
    }

    public final void reload() {
        String q = search.getValue() == null ? "" : search.getValue().trim().toLowerCase(Locale.ROOT);
        List<Row> rows = service.list().stream()
                .filter(r -> q.isEmpty() || r.template().getName().toLowerCase(Locale.ROOT).contains(q)
                        || r.template().getSubject().toLowerCase(Locale.ROOT).contains(q)
                        || (r.template().getDescription() != null && r.template().getDescription().toLowerCase(Locale.ROOT).contains(q)))
                .filter(r -> "All".equals(status.getValue()) || ("On".equals(status.getValue()) == r.template().isActive()))
                .filter(r -> "All".equals(channelFilter.getValue()) || ("Email".equals(channelFilter.getValue()) == (r.template().getChannel() == TemplateChannel.EMAIL)))
                .toList();

        grid.setItems(rows);
        grid.setVisible(!rows.isEmpty());
        empty.setVisible(rows.isEmpty());
        empty.removeAll();

        Span title = new Span(service.list().isEmpty() ? "No templates yet" : "No templates match");
        Span hint = new Span(service.list().isEmpty() ? "A template is the words an email or an in-app notification uses. Create one to get started."
                : "Change the search or the status filter.");
        empty.add(new com.vaadin.flow.component.html.Div(new com.vaadin.flow.component.html.Div(title), hint));
        title.getElement().getStyle().set("font-weight", "700");
    }

    private Div nameCell(Row r) {
        Span n = new Span(r.template().getName());
        n.addClassName("nc-name");
        // the channel sits beside the name (a column of its own made the list wider than the page)
        Span channel = Badges.of(r.template().getChannel().label(), r.template().getChannel() == TemplateChannel.EMAIL ? Tone.NEUTRAL : Tone.INFO);
        channel.getStyle().set("margin-left", "0.5rem");
        channel.addClassName("template-channel");
        Div title = new Div(n, channel);
        Span d = new Span(r.template().getDescription() == null ? "" : r.template().getDescription());
        d.addClassName("nc-muted");

        return new Div(title, d);
    }

    private static Span muted(String text) {
        Span s = new Span(text);
        s.addClassName("nc-muted");

        return s;
    }

    private HorizontalLayout actions(Row r) {
        HorizontalLayout row = new HorizontalLayout(
                icon(VaadinIcon.EDIT, "Edit " + r.template().getName(), () -> open(r.template(), r.template().getChannel())),
                icon(VaadinIcon.COPY_O, "Duplicate " + r.template().getName(), () -> duplicate(r.template())),
                icon(r.template().isActive() ? VaadinIcon.POWER_OFF : VaadinIcon.PLAY, (r.template().isActive() ? "Switch off " : "Switch on ") + r.template().getName(),
                        () -> toggle(r.template())),
                icon(VaadinIcon.TRASH, "Delete " + r.template().getName(), () -> delete(r)));
        row.setSpacing(false);

        return row;
    }

    static Button icon(VaadinIcon icon, String label, Runnable action) {
        Button b = new Button(new Icon(icon), e -> action.run());
        b.addThemeVariants(ButtonVariant.LUMO_TERTIARY, ButtonVariant.LUMO_ICON, ButtonVariant.LUMO_SMALL);
        b.setAriaLabel(label);
        b.getElement().setAttribute("title", label);

        return b;
    }

    private void open(NotificationTemplateEntity template, TemplateChannel channel) {
        new TemplateEditorDialog(service, template, channel, myEmail, () -> {
            changed.run();
            reload();
        }).open();
    }

    private void duplicate(NotificationTemplateEntity template) {
        service.duplicate(template.getId());
        UiFormat.success("A copy was created. It is switched off until you have read it.");
        changed.run();
        reload();
    }

    private void toggle(NotificationTemplateEntity template) {
        try {
            service.setActive(template.getId(), !template.isActive());
            changed.run();
            reload();
        } catch (AutomationValidationException ex) {
            UiFormat.error(ex.getMessage());
        }
    }

    private void delete(Row r) {
        if (r.rules() == 0) {
            ConfirmDialog confirm = new ConfirmDialog();
            confirm.setHeader("Delete \"" + r.template().getName() + "\"?");
            confirm.setText("No rule uses it. This cannot be undone.");
            confirm.setCancelable(true);
            confirm.setConfirmText("Delete");
            confirm.setConfirmButtonTheme("error primary");
            confirm.addConfirmListener(e -> {
                service.delete(r.template().getId(), null);
                UiFormat.success("Template deleted.");
                changed.run();
                reload();
            });
            confirm.open();

            return;
        }

        // rules depend on it: say which, and move them to another template in the same step
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("\"" + r.template().getName() + "\" is in use");

        ComboBox<NotificationTemplateEntity> other = new ComboBox<>("Move its rules to");
        other.setItems(service.list().stream().map(Row::template)
                .filter(t -> t.isActive() && !t.getId().equals(r.template().getId()) && t.getChannel() == r.template().getChannel()).toList());
        other.setItemLabelGenerator(NotificationTemplateEntity::getName);
        other.setWidthFull();
        other.setId("nc-template-move-to");

        String names = service.rulesUsing(r.template().getId()).stream().map(rule -> "\"" + rule.getName() + "\"").reduce((a, b) -> a + ", " + b).orElse("");
        Span why = new Span(r.rules() + " rule(s) use this template: " + names + ". Choose another template for them, then delete this one.");

        Button go = new Button("Move rules and delete", e -> {
            try {
                service.delete(r.template().getId(), other.getValue() == null ? null : other.getValue().getId());
                dialog.close();
                UiFormat.success("The rules were moved and the template deleted.");
                changed.run();
                reload();
            } catch (AutomationValidationException ex) {
                UiFormat.error(ex.getMessage());
            }
        });
        go.addThemeVariants(ButtonVariant.LUMO_PRIMARY, ButtonVariant.LUMO_ERROR);
        go.setId("nc-template-move-delete");

        dialog.add(new VerticalLayout(why, other));
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), go);
        dialog.open();
    }
}
