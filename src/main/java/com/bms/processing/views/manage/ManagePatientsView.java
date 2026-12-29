package com.bms.processing.views.manage;

import com.bms.processing.components.CaseRecordDialog;
import com.bms.processing.components.CaseRecordDialogFactory;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.PatientDeletionService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;

import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

@PageTitle("Manage Patients")
@PermitAll
@Route(value = "manage/patients", layout = MainLayout.class)
public class ManagePatientsView extends VerticalLayout {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final String CONFIRM_WORD = "DELETE";

    private final CaseRecordService caseRecordService;
    private final PatientDeletionService patientDeletionService;
    private final CurrentUserService currentUserService;
    private final CaseRecordDialogFactory dialogFactory;

    private final Grid<CaseRecordEntity> grid =
            new Grid<>(CaseRecordEntity.class, false);

    // Only built for administrators.
    private final Grid<CaseRecordEntity> pendingGrid =
            new Grid<>(CaseRecordEntity.class, false);

    private final TextField searchField = new TextField();
    private Tab pendingTab;

    public ManagePatientsView(
            CaseRecordService caseRecordService,
            PatientDeletionService patientDeletionService,
            CurrentUserService currentUserService,
            CaseRecordDialogFactory dialogFactory
    ) {
        this.caseRecordService = caseRecordService;
        this.patientDeletionService = patientDeletionService;
        this.currentUserService = currentUserService;
        this.dialogFactory = dialogFactory;

        setSizeFull();
        setPadding(true);
        setSpacing(true);

        Button addPatientButton = new Button("+ Add Patient");
        addPatientButton.getStyle()
                .set("background", "#2563eb")
                .set("color", "#ffffff")
                .set("border-radius", "10px")
                .set("font-weight", "700");

        com.bms.processing.components.ui.PageHeader header =
                com.bms.processing.components.ui.PageHeader.of("Patient Manager").actions(addPatientButton);

        searchField.setPlaceholder("Search by last name, first name, patient ID, or site...");
        searchField.setClearButtonVisible(true);
        searchField.setWidth("520px");
        searchField.addValueChangeListener(event -> refreshGrid());

        configureGrid();

        if (currentUserService.isAdmin()) {
            configurePendingGrid();
            refreshAll();

            VerticalLayout patientsTab = new VerticalLayout(searchField, grid);
            patientsTab.setSizeFull();
            patientsTab.setPadding(false);
            patientsTab.expand(grid);

            TabSheet tabs = new TabSheet();
            tabs.setSizeFull();
            tabs.add("Patients", patientsTab);

            pendingTab = new Tab();
            tabs.add(pendingTab, pendingGrid);
            updatePendingTabLabel();

            add(header, tabs);
            expand(tabs);
        } else {
            refreshAll();
            add(header, searchField, grid);
            expand(grid);
        }
    }

    private void configureGrid() {
        grid.setSizeFull();
        grid.setWidthFull();
        grid.addClassName("workflow-grid");

        grid.addThemeVariants(
                GridVariant.LUMO_ROW_STRIPES
        );

        grid.addColumn(CaseRecordEntity::getPatientLastName)
                .setHeader("Last")
                .setSortable(true)
                .setAutoWidth(true);

        grid.addColumn(CaseRecordEntity::getPatientFirstName)
                .setHeader("First")
                .setSortable(true)
                .setAutoWidth(true);

        grid.addColumn(CaseRecordEntity::getPatientId)
                .setHeader("Patient ID")
                .setSortable(true)
                .setAutoWidth(true);

        grid.addColumn(CaseRecordEntity::getSiteName)
                .setHeader("Site")
                .setSortable(true)
                .setAutoWidth(true);

        grid.addColumn(record ->
                        record.getPatientStatus() != null
                                ? record.getPatientStatus().name().replace("_", " ")
                                : "")
                .setHeader("Status")
                .setSortable(true)
                .setAutoWidth(true);

        grid.addColumn(record ->
                        record.getDateScanned() != null
                                ? record.getDateScanned().toString()
                                : "")
                .setHeader("Date Scanned")
                .setSortable(true)
                .setAutoWidth(true);

        grid.addItemClickListener(event -> openDialog(event.getItem()));
    }

    // Pending-deletion patients live only here, never in the normal patient list.
    private void configurePendingGrid() {
        pendingGrid.setSizeFull();
        pendingGrid.addClassName("workflow-grid");
        pendingGrid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES);

        pendingGrid.addColumn(CaseRecordEntity::getPatientLastName)
                .setHeader("Last").setSortable(true).setAutoWidth(true);
        pendingGrid.addColumn(CaseRecordEntity::getPatientFirstName)
                .setHeader("First").setSortable(true).setAutoWidth(true);
        pendingGrid.addColumn(CaseRecordEntity::getPatientId)
                .setHeader("Patient ID").setSortable(true).setAutoWidth(true);
        pendingGrid.addColumn(CaseRecordEntity::getDeletionRequestedBy)
                .setHeader("Requested By").setAutoWidth(true);
        pendingGrid.addColumn(record -> format(record.getDeletionRequestedAt()))
                .setHeader("Requested").setSortable(true).setAutoWidth(true);
        pendingGrid.addColumn(this::describeEligibility)
                .setHeader("Permanent Deletion").setAutoWidth(true);
        pendingGrid.addColumn(CaseRecordEntity::getDeletionReason)
                .setHeader("Reason").setFlexGrow(1);

        pendingGrid.addComponentColumn(record -> {
            Button restore = new Button("Restore", event -> restore(record));
            restore.addThemeVariants(ButtonVariant.LUMO_SMALL);

            Button delete = new Button("Delete Permanently", event -> openPermanentDeleteDialog(record));
            delete.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_ERROR);
            delete.setEnabled(patientDeletionService.findDeletionBlocker(record).isEmpty());

            return new HorizontalLayout(restore, delete);
        }).setHeader("Actions").setAutoWidth(true).setFlexGrow(0);

        pendingGrid.addItemClickListener(event -> openDialog(event.getItem()));
    }

    private void openDialog(CaseRecordEntity record) {
        dialogFactory.create(record, CaseRecordDialog.Mode.SUMMARY, this::refreshAll, null).open();
    }

    private String describeEligibility(CaseRecordEntity record) {
        var blocker = patientDeletionService.findDeletionBlocker(record);

        if (blocker.isEmpty()) {
            return "Eligible now";
        }

        if (record.isLegalHold()) {
            return "Legal hold";
        }

        LocalDateTime eligibleAt = record.getDeletionEligibleAt();

        if (eligibleAt != null && eligibleAt.isAfter(LocalDateTime.now())) {
            long days = Duration.between(LocalDateTime.now(), eligibleAt).toDays();
            return "In " + (days + 1) + " day(s) (" + format(eligibleAt) + ")";
        }

        return blocker.get();
    }

    private void restore(CaseRecordEntity record) {
        try {
            caseRecordService.restorePatient(record.getId(), currentUserService.getUsername());
            Notification.show("Patient restored.", 3000, Notification.Position.MIDDLE);
            refreshAll();
        } catch (InvalidWorkflowTransitionException ex) {
            showError(ex.getMessage());
            refreshAll();
        }
    }

    private void openPermanentDeleteDialog(CaseRecordEntity record) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Permanently Delete Patient");
        dialog.setWidth("540px");

        Span warning = new Span(
                "This permanently removes the patient record, issues, secure shares and all locally "
                        + "stored patient files. It cannot be undone. Studies stored on external "
                        + "PACS systems are not affected. An audit entry is kept."
        );
        warning.getStyle()
                .set("color", "var(--lumo-error-text-color)")
                .set("font-weight", "600");

        TextField confirmation = new TextField("Type " + CONFIRM_WORD + " to confirm");
        confirmation.setWidthFull();
        confirmation.setAutocomplete(com.vaadin.flow.component.textfield.Autocomplete.OFF);

        Button cancel = new Button("Cancel", event -> dialog.close());
        Button confirm = new Button("Delete Permanently");
        confirm.addThemeVariants(ButtonVariant.LUMO_PRIMARY, ButtonVariant.LUMO_ERROR);
        confirm.setEnabled(false);

        confirmation.setValueChangeMode(com.vaadin.flow.data.value.ValueChangeMode.EAGER);
        confirmation.addValueChangeListener(event ->
                confirm.setEnabled(CONFIRM_WORD.equals(event.getValue() == null ? "" : event.getValue().trim()))
        );

        confirm.addClickListener(event -> {
            try {
                var result = patientDeletionService.permanentlyDeletePatient(
                        record.getId(),
                        currentUserService.getUsername()
                );

                Notification.show(
                        "Patient permanently deleted (" + result.filesQueued() + " file(s) removed).",
                        4000,
                        Notification.Position.MIDDLE
                );
            } catch (InvalidWorkflowTransitionException ex) {
                showError(ex.getMessage());
            }

            dialog.close();
            refreshAll();
        });

        VerticalLayout content = new VerticalLayout(warning, confirmation);
        content.setPadding(false);

        dialog.add(content);
        dialog.getFooter().add(cancel, confirm);
        dialog.open();
    }

    private void refreshAll() {
        refreshGrid();

        if (currentUserService.isAdmin()) {
            pendingGrid.setItems(caseRecordService.findPendingDeletion());
            updatePendingTabLabel();
        }
    }

    private void updatePendingTabLabel() {
        if (pendingTab != null) {
            pendingTab.setLabel("Pending Deletion (" + caseRecordService.findPendingDeletion().size() + ")");
        }
    }

    private void refreshGrid() {
        String filter = searchField.getValue() == null
                ? ""
                : searchField.getValue().trim().toLowerCase();

        // findAll() returns active patients only
        grid.setItems(
                caseRecordService.findAll()
                        .stream()
                        .filter(record ->
                                filter.isEmpty()
                                        || contains(record.getPatientLastName(), filter)
                                        || contains(record.getPatientFirstName(), filter)
                                        || contains(record.getPatientId(), filter)
                                        || contains(record.getSiteName(), filter)
                                        || contains(
                                                record.getPatientStatus() != null
                                                        ? record.getPatientStatus().name()
                                                        : "",
                                                filter
                                        )
                        )
                        .toList()
        );
    }

    private String format(LocalDateTime value) {
        return value == null ? "" : DATE_TIME.format(value);
    }

    private void showError(String message) {
        Notification.show(message, 4000, Notification.Position.MIDDLE)
                .addThemeVariants(NotificationVariant.LUMO_ERROR);
    }

    private boolean contains(String value, String filter) {
        return value != null && value.toLowerCase().contains(filter);
    }
}
