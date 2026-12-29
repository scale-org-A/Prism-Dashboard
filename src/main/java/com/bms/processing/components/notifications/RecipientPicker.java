package com.bms.processing.components.notifications;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.service.notification.automation.RecipientKind;
import com.bms.processing.service.notification.automation.RecipientRef;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.Icon;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.EmailField;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Chooses recipients for a rule, an escalation or a saved group: a list of what is chosen (each entry can be removed) and one row
 * to add the next, whose value field fits the kind (a person, a role, an organization group, an address, a saved group).
 * Dynamic kinds that need no value (the responsible organization, the case operator, the site contacts) are added with one click.
 */
public class RecipientPicker extends VerticalLayout {

    private static final List<String> ROLES = List.of("ADMIN", "USER", "VIEWER");

    private final NotificationDirectory directory;
    private final boolean allowGroups;
    private final List<RecipientRef> value = new ArrayList<>();
    private final Div chips = new Div();
    private final Select<RecipientKind> kind = new Select<>();
    private final ComboBox<AppUserEntity> person = new ComboBox<>("Person");
    private final Select<String> role = new Select<>();
    private final ComboBox<String> group = new ComboBox<>("Organization group");
    private final EmailField address = new EmailField("Email address");
    private final ComboBox<Long> saved = new ComboBox<>("Saved group");
    private final Button add = new Button("Add", VaadinIcon.PLUS.create());
    private final Span empty = new Span("Nobody is chosen yet.");
    private Consumer<List<RecipientRef>> onChange = list -> { };

    public RecipientPicker(NotificationDirectory directory, boolean allowGroups) {
        this.directory = directory;
        this.allowGroups = allowGroups;

        setPadding(false);
        setSpacing(true);
        getElement().setAttribute("role", "group");

        chips.addClassName("nc-chips");
        chips.getElement().setAttribute("aria-live", "polite");
        empty.addClassName("nc-muted");

        kind.setLabel("Add a recipient");
        kind.setItems(java.util.Arrays.stream(RecipientKind.values()).filter(k -> NotificationDirectory.offered(k, allowGroups)).toList());
        kind.setItemLabelGenerator(RecipientKind::label);
        kind.setValue(RecipientKind.USER);
        kind.setWidth("18rem");
        kind.addValueChangeListener(e -> switchKind());

        person.setItems(directory.users());
        person.setItemLabelGenerator(u -> u.label() + (u.getEmail() == null ? "" : " (" + u.getEmail() + ")"));
        person.setWidth("20rem");
        person.setPlaceholder("Search people who have signed in");

        role.setLabel("Role");
        role.setItems(ROLES);
        role.setItemLabelGenerator(NotificationDirectory::capitalized);

        group.setItems(directory.keycloakGroups());
        group.setPlaceholder("For example PRISM or BMS");

        address.setClearButtonVisible(true);
        address.setWidth("20rem");
        address.setHelperText("Receives email only, with no patient information.");

        saved.setItems(directory.groups().stream().filter(g -> g.group().isActive()).map(g -> g.group().getId()).toList());
        saved.setItemLabelGenerator(id -> directory.groupName(String.valueOf(id)));

        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        add.addClassName("nc-recipient-add");
        kind.addClassName("nc-recipient-kind");
        person.addClassName("nc-recipient-person");
        role.addClassName("nc-recipient-role");
        group.addClassName("nc-recipient-group");
        address.addClassName("nc-recipient-address");
        saved.addClassName("nc-recipient-saved");
        add.addClickListener(e -> addCurrent());

        HorizontalLayout row = new HorizontalLayout(kind, person, role, group, address, saved, add);
        row.setDefaultVerticalComponentAlignment(FlexComponent.Alignment.END);
        row.setWrap(true);
        row.setWidthFull();

        add(chips, empty, row);
        switchKind();
        render();
    }

    public void setOnChange(Consumer<List<RecipientRef>> onChange) {
        this.onChange = onChange;
    }

    public List<RecipientRef> getValue() {
        return List.copyOf(value);
    }

    public void setValue(List<RecipientRef> refs) {
        value.clear();
        value.addAll(refs);
        render();
    }

    private void switchKind() {
        RecipientKind k = kind.getValue();

        person.setVisible(k == RecipientKind.USER);
        role.setVisible(k == RecipientKind.ROLE);
        group.setVisible(k == RecipientKind.KEYCLOAK_GROUP);
        address.setVisible(k == RecipientKind.EXTERNAL_EMAIL);
        saved.setVisible(k == RecipientKind.GROUP);
        add.setText(k != null && !k.needsValue() ? "Add " + k.label().toLowerCase() : "Add");
    }

    private void addCurrent() {
        RecipientKind k = kind.getValue();
        RecipientRef ref = null;

        if (k == null) {
            return;
        }

        switch (k) {
            case USER -> ref = person.getValue() == null ? null : RecipientRef.user(person.getValue().getSubject());
            case ROLE -> ref = role.getValue() == null ? null : RecipientRef.role(role.getValue());
            case KEYCLOAK_GROUP -> ref = group.getValue() == null || group.getValue().isBlank() ? null : RecipientRef.group(group.getValue());
            case EXTERNAL_EMAIL -> ref = address.isEmpty() || address.isInvalid() ? null : RecipientRef.external(address.getValue());
            case GROUP -> ref = saved.getValue() == null ? null : RecipientRef.savedGroup(saved.getValue());
            default -> ref = new RecipientRef(k, null);
        }

        if (ref == null) {
            return;
        }

        RecipientRef chosen = ref;

        if (value.stream().noneMatch(existing -> existing.kind() == chosen.kind() && Objects.equals(normalize(existing.value()), normalize(chosen.value())))) {
            value.add(chosen);
        }

        person.clear();
        role.clear();
        group.clear();
        address.clear();
        saved.clear();
        render();
        onChange.accept(getValue());
    }

    private static String normalize(String v) {
        return v == null ? null : v.trim().toLowerCase();
    }

    private void render() {
        chips.removeAll();
        empty.setVisible(value.isEmpty());

        for (RecipientRef ref : new ArrayList<>(value)) {
            Span chip = new Span(new Span(directory.describe(ref)));
            chip.addClassName("nc-chip");

            if (ref.kind().isExternal()) {
                chip.addClassName("nc-chip--outside");
                chip.getElement().setAttribute("title", "Outside Prism: email only, no patient information");
            }

            if (ref.kind().isDynamic()) {
                chip.getElement().setAttribute("title", ref.kind().hint());
            }

            Button remove = new Button(new Icon(VaadinIcon.CLOSE_SMALL), e -> {
                value.remove(ref);
                render();
                onChange.accept(getValue());
            });
            remove.addThemeVariants(ButtonVariant.LUMO_TERTIARY_INLINE, ButtonVariant.LUMO_SMALL);
            remove.setAriaLabel("Remove " + directory.describe(ref));
            remove.addClassName("nc-recipient-remove");
            chip.add(remove);
            chips.add(chip);
        }
    }

    /** For tests and the editor: the component to focus first. */
    public Component firstField() {
        return kind;
    }
}
