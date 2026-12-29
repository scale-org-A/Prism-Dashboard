package com.bms.processing.components;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseAssignmentEventEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.OwningTeam;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.task.CaseOwnershipService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.details.Details;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import org.springframework.security.access.AccessDeniedException;

import java.util.Optional;

/**
 * Who is responsible for a patient, on the Overview. The organization (Prism or BMS) follows from the workflow status and
 * cannot be edited here; the individual operator can be assigned by the people who are allowed to (see
 * {@link CaseOwnershipService}). The buttons are a courtesy: the service decides.
 */
public class CaseOwnershipPanel extends VerticalLayout {

    private final CaseRecordEntity record;
    private final CaseOwnershipService ownership;

    private final Div teamLine = new Div();
    private final Div operatorLine = new Div();
    private final Button assign = new Button("Assign…");
    private final Grid<CaseAssignmentEventEntity> historyGrid = new Grid<>(CaseAssignmentEventEntity.class, false);

    public CaseOwnershipPanel(CaseRecordEntity record, CaseOwnershipService ownership) {
        this.record = record;
        this.ownership = ownership;

        setId("ownership-panel");
        setPadding(false);
        setSpacing(false);
        setWidthFull();
        addClassNames("prism-card");

        H4 heading = new H4("Ownership");
        heading.getStyle().set("margin", "0 0 0.5rem 0");

        teamLine.setId("ownership-team");
        operatorLine.setId("ownership-operator");

        assign.setId("ownership-assign");
        assign.addThemeVariants(ButtonVariant.LUMO_SMALL);
        assign.addClickListener(e -> openAssign());

        HorizontalLayout operatorRow = new HorizontalLayout(operatorLine, assign);
        operatorRow.setAlignItems(FlexComponent.Alignment.CENTER);
        operatorRow.setPadding(false);

        historyGrid.setId("ownership-history");
        historyGrid.addThemeVariants(GridVariant.LUMO_COMPACT, GridVariant.LUMO_ROW_STRIPES);
        historyGrid.addColumn(e -> UiFormat.dateTime(e.getCreatedAt())).setHeader("When").setAutoWidth(true).setFlexGrow(0);
        historyGrid.addColumn(CaseOwnershipPanel::describe).setHeader("What").setFlexGrow(1);
        historyGrid.addColumn(CaseAssignmentEventEntity::getActor).setHeader("By").setAutoWidth(true).setFlexGrow(0);
        historyGrid.setAllRowsVisible(true);

        Details history = new Details("Ownership history", historyGrid);
        history.setId("ownership-history-details");

        add(heading, teamLine, operatorRow, history);

        refresh();
    }

    private void refresh() {
        Optional<OwningTeam> team = ownership.teamOf(record.getId());
        Optional<CaseAssignmentEntity> operator = ownership.ownerOf(record.getId());

        teamLine.removeAll();
        teamLine.add(new Span("Responsible organization: "));

        if (team.isPresent()) {
            Span badge = Badges.of(team.get().label(), team.get() == OwningTeam.PRISM ? Tone.INFO : Tone.SUCCESS);
            badge.setId("ownership-team-badge");
            badge.getElement().setAttribute("data-team", team.get().name());
            teamLine.add(badge);
        } else {
            teamLine.add(new Span("none (cancelled)"));
        }

        operatorLine.removeAll();
        operatorLine.getElement().setAttribute("data-assigned", operator.isPresent() ? "true" : "false");
        operatorLine.add(new Span("Assigned " + (team.map(t -> t.label() + " operator").orElse("operator")) + ": "));
        operatorLine.add(operator
                .map(o -> new Span(o.getOwnerName() + " (since " + UiFormat.dateTime(o.getAssignedAt()) + ")"))
                .orElseGet(() -> new Span("Unassigned")));

        boolean may = !record.isPendingDeletion() && team.isPresent() && ownership.mayAssign(record.getId());

        assign.setVisible(may);
        assign.setText(operator.isPresent() ? "Reassign…" : "Assign…");

        historyGrid.setItems(ownership.historyOf(record.getId()));
    }

    private void openAssign() {
        Optional<OwningTeam> team = ownership.teamOf(record.getId());

        if (team.isEmpty()) {
            return;
        }

        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Assign the " + team.get().label() + " operator");
        dialog.setWidth("460px");

        ComboBox<AppUserEntity> person = new ComboBox<>(team.get().label() + " operator");
        person.setId("ownership-person");
        person.setItems(ownership.assignableUsers(record.getId()));
        person.setItemLabelGenerator(AppUserEntity::label);
        person.setClearButtonVisible(true);
        person.setWidthFull();
        person.setHelperText("Only " + team.get().label() + " people are listed. Leave empty to release the case. People appear here after their first sign-in.");

        ownership.ownerOf(record.getId()).flatMap(o -> ownership.assignableUsers(record.getId()).stream()
                .filter(u -> u.getSubject().equals(o.getOwnerUserId())).findFirst()).ifPresent(person::setValue);

        TextField note = new TextField("Note (optional)");
        note.setId("ownership-note");
        note.setWidthFull();

        Button save = new Button("Save", e -> {
            try {
                ownership.assign(record.getId(), person.getValue() == null ? null : person.getValue().getSubject(), note.getValue());
                UiFormat.success("Assignment updated.");
                dialog.close();
                refresh();
            } catch (InvalidWorkflowTransitionException ex) {
                UiFormat.error(ex.getMessage());
            } catch (AccessDeniedException ex) {
                UiFormat.error("You are not authorized to do that.");
            }
        });
        save.setId("ownership-save");
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(new VerticalLayout(person, note));
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), save);
        dialog.open();
    }

    /** One line of the ownership history. Rows written before team ownership existed have no type and read as assignments. */
    static String describe(CaseAssignmentEventEntity e) {
        String type = e.getEventType();

        if ("TEAM_TRANSFER".equals(type)) {
            return (e.getToTeam() == null ? "No team is responsible any more"
                    : "Responsibility passed from " + (e.getFromTeam() == null ? "no team" : e.getFromTeam().label()) + " to " + e.getToTeam().label())
                    + (e.getFromName() == null ? "" : "; assignment of " + e.getFromName() + " cleared");
        }

        if ("RELEASED".equals(type) || (type == null && e.getToName() == null)) {
            return "Released" + (e.getFromName() == null ? "" : " (was " + e.getFromName() + ")");
        }

        String how = "AUTO_ASSIGNED".equals(type) ? " automatically" + (e.getNote() == null ? "" : " (" + e.getNote().toLowerCase() + ")") : "";
        String text = "Assigned to " + e.getToName() + how + (e.getFromName() == null ? "" : ", was " + e.getFromName());

        return "AUTO_ASSIGNED".equals(type) || e.getNote() == null ? text : text + ": " + e.getNote();
    }
}
