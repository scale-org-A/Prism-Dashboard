package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.RecipientGroupEntity;
import com.bms.processing.service.notification.automation.AutomationValidationException;
import com.bms.processing.service.notification.automation.NotificationRuleService;
import com.bms.processing.service.notification.automation.RecipientGroupService;
import com.bms.processing.service.notification.automation.RecipientGroupService.Row;
import com.bms.processing.service.notification.automation.RecipientRef;
import com.bms.processing.service.notification.automation.RuleRecipientResolver;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;

import java.util.List;
import java.util.Locale;
import java.util.stream.Collectors;

/**
 * The Recipients and Groups workspace. Reusable named groups are built here and then named by rules; underneath is the list of people
 * Prism can notify (everyone who has signed in), so an administrator can see who belongs to which organization and role before choosing
 * them. A group lists recipients the way a rule does; the people are worked out when a notification is delivered, so changing a group changes every rule
 * that uses it.
 */
public class RecipientsPanel extends Div {

    private final RecipientGroupService service;
    private final NotificationRuleService ruleService;
    private final NotificationDirectory directory;
    private final Runnable changed;

    private final TextField groupSearch = new TextField("Search groups");
    private final Grid<Row> groupGrid = new Grid<>(Row.class, false);
    private final Div groupEmpty = new Div();
    private final TextField peopleSearch = new TextField("Search people");
    private final Grid<AppUserEntity> peopleGrid = new Grid<>(AppUserEntity.class, false);

    public RecipientsPanel(RecipientGroupService service, NotificationRuleService ruleService, NotificationDirectory directory, Runnable changed) {
        this.service = service;
        this.ruleService = ruleService;
        this.directory = directory;
        this.changed = changed;

        addClassName("nc-page");

        add(groupsCard(), peopleCard());
        reload();
    }

    // ------------------------------------------------------------------ groups

    private Div groupsCard() {
        groupSearch.setPlaceholder("Group name or description");
        groupSearch.setClearButtonVisible(true);
        groupSearch.setValueChangeMode(ValueChangeMode.LAZY);
        groupSearch.setId("nc-group-search");
        groupSearch.addValueChangeListener(e -> reload());

        Button create = new Button("New group", VaadinIcon.PLUS.create(), e -> openGroup(null));
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        create.setId("nc-group-create");

        Div spacer = new Div();
        spacer.addClassName("nc-toolbar__spacer");

        Div toolbar = new Div(groupSearch, spacer, create);
        toolbar.addClassName("nc-toolbar");

        groupGrid.setId("nc-group-grid");
        groupGrid.addClassName("nc-grid");
        groupGrid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_NO_BORDER);
        groupGrid.setAllRowsVisible(true);
        groupGrid.addComponentColumn(r -> {
            Span n = new Span(r.group().getName());
            n.addClassName("nc-name");
            Span d = new Span(r.group().getDescription() == null ? "" : r.group().getDescription());
            d.addClassName("nc-muted");

            return new Div(n, d);
        }).setHeader("Group").setFlexGrow(2).setAutoWidth(true);
        groupGrid.addColumn(r -> directory.summarize(r.members(), 3)).setHeader("Who is in it").setFlexGrow(3).setAutoWidth(true);
        groupGrid.addColumn(r -> r.rules() == 0 ? "Not used" : r.rules() + " use" + (r.rules() == 1 ? "" : "s")).setHeader("Used by").setAutoWidth(true);
        groupGrid.addComponentColumn(r -> r.group().isActive() ? Badges.of("On", Tone.SUCCESS) : Badges.of("Off", Tone.NEUTRAL)).setHeader("Status").setAutoWidth(true);
        groupGrid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFlexGrow(0);

        groupEmpty.addClassName("nc-empty");
        groupEmpty.setId("nc-group-empty");

        Div card = new Div(new H3("Recipient groups"),
                note("A group is a reusable list, for example \"Prism leads\". A rule that names the group reaches whoever is in it when the event happens."),
                toolbar, groupGrid, groupEmpty);
        card.addClassName("nc-card");

        return card;
    }

    private static Div note(String text) {
        Div n = new Div();
        n.addClassName("nc-note");
        n.setText(text);

        return n;
    }

    private HorizontalLayout actions(Row r) {
        HorizontalLayout row = new HorizontalLayout(
                TemplatesPanel.icon(VaadinIcon.EDIT, "Edit " + r.group().getName(), () -> openGroup(r)),
                TemplatesPanel.icon(VaadinIcon.COPY_O, "Duplicate " + r.group().getName(), () -> {
                    service.duplicate(r.group().getId());
                    UiFormat.success("A copy was created.");
                    afterChange();
                }),
                TemplatesPanel.icon(VaadinIcon.TRASH, "Delete " + r.group().getName(), () -> delete(r)));
        row.setSpacing(false);

        return row;
    }

    private void delete(Row r) {
        if (r.rules() == 0) {
            ConfirmDialog confirm = new ConfirmDialog();
            confirm.setHeader("Delete \"" + r.group().getName() + "\"?");
            confirm.setText("Nothing uses it. This cannot be undone.");
            confirm.setCancelable(true);
            confirm.setConfirmText("Delete");
            confirm.setConfirmButtonTheme("error primary");
            confirm.addConfirmListener(e -> {
                service.delete(r.group().getId(), null);
                UiFormat.success("Group deleted.");
                afterChange();
            });
            confirm.open();

            return;
        }

        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("\"" + r.group().getName() + "\" is in use");

        ComboBox<RecipientGroupEntity> other = new ComboBox<>("Move them to");
        other.setItems(service.list().stream().map(Row::group).filter(g -> g.isActive() && !g.getId().equals(r.group().getId())).toList());
        other.setItemLabelGenerator(RecipientGroupEntity::getName);
        other.setWidthFull();
        other.setId("nc-group-move-to");

        Span why = new Span("These use the group: " + String.join(", ", service.usedBy(r.group().getId())) + ". Choose another group for them, then delete this one.");
        Button go = new Button("Move and delete", e -> {
            try {
                service.delete(r.group().getId(), other.getValue() == null ? null : other.getValue().getId());
                dialog.close();
                UiFormat.success("Moved and deleted.");
                afterChange();
            } catch (AutomationValidationException ex) {
                UiFormat.error(ex.getMessage());
            }
        });
        go.addThemeVariants(ButtonVariant.LUMO_PRIMARY, ButtonVariant.LUMO_ERROR);
        go.setId("nc-group-move-delete");

        dialog.add(new VerticalLayout(why, other));
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), go);
        dialog.open();
    }

    private void openGroup(Row existing) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(existing == null ? "New recipient group" : "Edit recipient group");
        dialog.setWidth("52rem");
        dialog.setMaxWidth("96vw");
        dialog.setCloseOnOutsideClick(false);

        TextField name = new TextField("Group name");
        name.setId("nc-group-name");
        name.setWidthFull();
        name.setRequired(true);
        name.setMaxLength(100);
        TextField description = new TextField("Description");
        description.setWidthFull();
        description.setMaxLength(500);
        Checkbox active = new Checkbox("Available for rules to use", true);
        RecipientPicker picker = new RecipientPicker(directory, false);
        Div who = new Div();
        who.addClassName("nc-note");
        who.setId("nc-group-who");
        Div problems = new Div();

        if (existing != null) {
            name.setValue(existing.group().getName());
            description.setValue(existing.group().getDescription() == null ? "" : existing.group().getDescription());
            active.setValue(existing.group().isActive());
            picker.setValue(existing.members());
        }

        Runnable refreshWho = () -> {
            who.removeAll();
            NotificationRuleService.Preview p = ruleService.preview(new NotificationRuleService.Draft(null, "", null, null, false, List.of(), null, null, null,
                    true, false, null, picker.getValue(), null, List.of(), null));

            who.add(new Span("Today this reaches " + p.people() + " signed-in " + (p.people() == 1 ? "person" : "people")
                    + (p.outside() > 0 ? " and " + p.outside() + " outside address" + (p.outside() == 1 ? "" : "es") : "") + ". "));

            p.lines().stream().filter(l -> !l.people().isEmpty()).forEach(l -> who.add(new Div(new Span(l.text() + ": " + String.join(", ", l.people())))));
            p.problems().stream().filter(x -> !x.equals("Nobody is chosen yet.")).forEach(x -> who.add(new Div(new Span("⚠ " + x))));
        };
        picker.setOnChange(list -> refreshWho.run());
        refreshWho.run();

        Button save = new Button("Save group", e -> {
            try {
                service.save(new RecipientGroupService.Draft(existing == null ? null : existing.group().getId(), name.getValue(), description.getValue(),
                        active.getValue(), picker.getValue()));
                dialog.close();
                UiFormat.success("Group saved.");
                afterChange();
            } catch (AutomationValidationException ex) {
                problems.removeAll();
                problems.add(TemplateEditorDialog.problems(ex.problems()));
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        save.setId("nc-group-save");

        VerticalLayout body = new VerticalLayout(name, description, active, new H3("Members"), picker, who, problems);
        body.setPadding(false);
        dialog.add(body);
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), save);
        dialog.open();
        name.focus();
    }

    // ------------------------------------------------------------------ people

    private Div peopleCard() {
        peopleSearch.setPlaceholder("Name, email, role or organization");
        peopleSearch.setClearButtonVisible(true);
        peopleSearch.setValueChangeMode(ValueChangeMode.LAZY);
        peopleSearch.setId("nc-people-search");
        peopleSearch.addValueChangeListener(e -> reload());

        peopleGrid.setId("nc-people-grid");
        peopleGrid.addClassName("nc-grid");
        peopleGrid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_NO_BORDER);
        peopleGrid.setHeight("22rem");
        peopleGrid.addColumn(AppUserEntity::label).setHeader("Name").setAutoWidth(true).setFlexGrow(2);
        peopleGrid.addColumn(u -> String.join(", ", u.groups())).setHeader("Organization").setAutoWidth(true);
        peopleGrid.addColumn(u -> u.roles().stream().map(NotificationDirectory::capitalized).collect(Collectors.joining(", "))).setHeader("Roles").setAutoWidth(true);
        peopleGrid.addComponentColumn(u -> !RuleRecipientResolver.validAddress(u.getEmail()) ? Badges.of("No email", Tone.WARNING, "Cannot be reached by email")
                : Badges.of("Email on file", Tone.SUCCESS)).setHeader("Email").setAutoWidth(true);
        peopleGrid.addComponentColumn(u -> RuleRecipientResolver.readsPatientWork(u) ? Badges.of("Yes", Tone.SUCCESS)
                : Badges.of("No", Tone.NEUTRAL, "Not told about cases: this account cannot see patient work")).setHeader("Told about cases").setAutoWidth(true);

        Div card = new Div(new H3("People you can notify"),
                note("Everyone who has signed in to Prism. Only people who can see patient work are told about cases, and notifications never contain patient details."),
                peopleSearch, peopleGrid);
        card.addClassName("nc-card");

        return card;
    }

    // ------------------------------------------------------------------ data

    private void afterChange() {
        directory.refresh();
        changed.run();
        reload();
    }

    public final void reload() {
        String q = groupSearch.getValue() == null ? "" : groupSearch.getValue().trim().toLowerCase(Locale.ROOT);
        List<Row> rows = service.list().stream().filter(r -> q.isEmpty() || r.group().getName().toLowerCase(Locale.ROOT).contains(q)
                || (r.group().getDescription() != null && r.group().getDescription().toLowerCase(Locale.ROOT).contains(q))).toList();

        groupGrid.setItems(rows);
        groupGrid.setVisible(!rows.isEmpty());
        groupEmpty.setVisible(rows.isEmpty());
        groupEmpty.removeAll();
        groupEmpty.add(new Div(new Span(service.list().isEmpty() ? "No recipient groups yet" : "No groups match")),
                new Span(service.list().isEmpty() ? "Create a group to reuse the same people in several rules." : "Change the search."));

        String p = peopleSearch.getValue() == null ? "" : peopleSearch.getValue().trim().toLowerCase(Locale.ROOT);
        directory.refresh();
        peopleGrid.setItems(directory.users().stream().filter(u -> p.isEmpty() || u.label().toLowerCase(Locale.ROOT).contains(p)
                || (u.getEmail() != null && u.getEmail().toLowerCase(Locale.ROOT).contains(p))
                || String.join(" ", u.groups()).toLowerCase(Locale.ROOT).contains(p)
                || String.join(" ", u.roles()).toLowerCase(Locale.ROOT).contains(p)).toList());
    }
}
