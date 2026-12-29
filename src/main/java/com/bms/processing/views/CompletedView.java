package com.bms.processing.views;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.components.CaseRecordDialog;
import com.bms.processing.components.CaseRecordDialogFactory;
import com.bms.processing.components.InvoiceSentDateField;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.entity.AuditEventEntity;
import com.bms.processing.service.PatientFileService;
import com.bms.processing.service.DicomConfigService;
import com.bms.processing.service.DicomService;
import com.bms.processing.service.DicomRetrieveService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.SecureShareService;
import com.bms.processing.service.CaseCorrectionService;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;
import org.springframework.beans.factory.annotation.Value;

import java.time.LocalDateTime;
import java.util.Comparator;

@PageTitle("Completed")
@PermitAll
@Route(value = "completed", layout = MainLayout.class)
public class CompletedView extends VerticalLayout {

    private final CaseRecordService caseRecordService;
    private final AuditEventService auditEventService;
    private final Grid<CaseRecordEntity> grid = new Grid<>(CaseRecordEntity.class, false);
    private final TextField searchField = new TextField();
    private final PatientFileService patientFileService;
    private final String baseStoragePath;
    private final DicomConfigService dicomConfigService;
    private final DicomService dicomService;
    private final DicomRetrieveService dicomRetrieveService;
    private final CurrentUserService currentUserService;
    private final CaseIssueService caseIssueService;
    private final SecureShareService secureShareService;
    private final CaseRecordDialogFactory dialogFactory;
    private final CaseCorrectionService correctionService;
    private java.util.Map<Long, CaseCorrectionService.CorrectionSummary> correctionSummaries = java.util.Map.of();

    public CompletedView(
            CaseRecordService caseRecordService,
            AuditEventService auditEventService,
            PatientFileService patientFileService,
            @Value("${prism.files.storage-path}") String baseStoragePath,
            DicomConfigService dicomConfigService,
            DicomService dicomService,
            DicomRetrieveService dicomRetrieveService,
            CurrentUserService currentUserService,
            CaseIssueService caseIssueService,
            SecureShareService secureShareService,
            CaseRecordDialogFactory dialogFactory,
            CaseCorrectionService correctionService
    ) {
            this.caseRecordService = caseRecordService;
            this.auditEventService = auditEventService;
            this.patientFileService = patientFileService;
            this.baseStoragePath = baseStoragePath;
            this.dicomConfigService = dicomConfigService;
            this.dicomService = dicomService;
            this.dicomRetrieveService = dicomRetrieveService;
            this.currentUserService = currentUserService;
            this.caseIssueService = caseIssueService;
            this.secureShareService = secureShareService;
        this.dialogFactory = dialogFactory;
        this.correctionService = correctionService;

        setSizeFull();
        setPadding(true);
        setSpacing(true);

        searchField.setPlaceholder("Search last name, ID, or site");
		searchField.setClearButtonVisible(true);
		searchField.setWidth("420px");
		searchField.addValueChangeListener(event -> refreshCompletedGrid());

        com.bms.processing.components.ui.PageHeader header = com.bms.processing.components.ui.PageHeader.of("Completed");

        configureGrid();
        refreshCompletedGrid();

        grid.addItemClickListener(event ->
                dialogFactory.create(event.getItem(), CaseRecordDialog.Mode.COMPLETED, this::refreshCompletedGrid, null).open()
        );

        add(header, searchField, grid);
        expand(grid);
    }

    private void configureGrid() {
        grid.setSizeFull();
        grid.setWidthFull();
        grid.addClassName("workflow-grid");

        grid.addThemeVariants(
                GridVariant.LUMO_ROW_STRIPES
    );


        grid.addColumn(CaseRecordEntity::getPatientLastName)
                .setHeader("Patient Last")
                .setAutoWidth(true);

        grid.addColumn(CaseRecordEntity::getPatientFirstName)
                .setHeader("Patient First")
                .setAutoWidth(true);

        grid.addColumn(CaseRecordEntity::getPatientId)
                .setHeader("Patient ID")
                .setAutoWidth(true);

        grid.addColumn(CaseRecordEntity::getSiteName)
                .setHeader("Site Name")
                .setAutoWidth(true);

        grid.addColumn(record -> nullSafe(record.getFunder()))
                .setHeader("Funder")
                .setAutoWidth(true);

        grid.addColumn(record -> formatDateTime(record.getProcessedDate()))
                .setHeader("Processed Date")
                .setAutoWidth(true);

        // distinguishes a case that is completed from one reopened for correction
        grid.addComponentColumn(record -> {
            var summary = correctionSummaries.get(record.getId());
            Span badge = new Span();

            if (record.getPatientStatus() == PatientStatus.REPORT_CORRECTION_REQUIRED) {
                badge.setText("Correction in progress");
                badge.getElement().getThemeList().add("badge warning");
            } else if (summary != null && summary.total() > 0) {
                badge.setText("Corrected (" + summary.total() + ")");
                badge.getElement().getThemeList().add("badge contrast");
            }

            return badge;
        }).setHeader("Correction").setAutoWidth(true);

        grid.addColumn(record -> formatDateTime(record.getCompletedDate()))
                .setHeader("Completed Date")
                .setAutoWidth(true);

        grid.addComponentColumn(record -> buildStatusChip(formatEnum(record.getPatientStatus())))
                .setHeader("Status")
                .setAutoWidth(true);

        // new invoice sent component column, fixing for issue 17 on github - updated 08182026
        // single shared Invoice Sent control (backlog 17)
        grid.addComponentColumn(record -> new InvoiceSentDateField(
                record, caseRecordService, currentUserService, this::refreshCompletedGrid))
        .setHeader("Invoice Sent Date")
        .setAutoWidth(true);

        grid.addComponentColumn(record -> {
            Span noteFlag = new Span("!");
            noteFlag.getStyle()
                    .set("font-weight", "700")
                    .set("cursor", "pointer")
                    .set("color", "var(--lumo-error-text-color)");

            boolean hasNotes =
                    (record.getNotes() != null && !record.getNotes().trim().isEmpty()) ||
                    (record.getImekaErrorNote() != null && !record.getImekaErrorNote().trim().isEmpty()) ||
                    (record.getDuramapErrorNote() != null && !record.getDuramapErrorNote().trim().isEmpty()) ||
                    (record.getNeuroreaderErrorNote() != null && !record.getNeuroreaderErrorNote().trim().isEmpty());

            noteFlag.setVisible(hasNotes);
            noteFlag.getElement().setProperty("title", hasNotes ? "View notes" : "");

            noteFlag.getElement().addEventListener("click", e -> openNotesDialog(record))
                    .addEventData("event.stopPropagation()");

            return noteFlag;
        }).setHeader("Notes").setAutoWidth(true);
    }

    private void refreshCompletedGrid() {
        // cases reopened for correction stay visible here, clearly marked, because they were completed
        var visible = caseRecordService.findAll().stream()
                .filter(record -> record.getPatientStatus() == PatientStatus.COMPLETED
                        || (record.getPatientStatus() == PatientStatus.REPORT_CORRECTION_REQUIRED
                                && record.getCompletedDate() != null))
                .toList();

        correctionSummaries = correctionService.summarize(
                visible.stream().map(CaseRecordEntity::getId).toList());

        grid.setItems(
                visible.stream()
                .sorted(
                        Comparator.comparing(
                                CaseRecordEntity::getCompletedDate,
                                Comparator.nullsLast(Comparator.reverseOrder())
                        )
                        .thenComparing(
                                CaseRecordEntity::getPatientLastName,
                                Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)
                        )
                )
                .toList()
        );
    }

    private void openNotesDialog(CaseRecordEntity record) {
        com.vaadin.flow.component.dialog.Dialog dialog = new com.vaadin.flow.component.dialog.Dialog();
        dialog.setHeaderTitle("Case Notes");
        dialog.setWidth("700px");

        VerticalLayout layout = new VerticalLayout();
        layout.setPadding(false);
        layout.setSpacing(true);
        layout.setWidthFull();

        addNoteSection(layout, "Processing Notes", record.getNotes());
        addNoteSection(layout, "IMEKA Error Notes", record.getImekaErrorNote());
        addNoteSection(layout, "DuraMap Error Notes", record.getDuramapErrorNote());
        addNoteSection(layout, "Neuroreader Error Notes", record.getNeuroreaderErrorNote());

        com.vaadin.flow.component.button.Button closeButton =
                new com.vaadin.flow.component.button.Button("Close", e -> dialog.close());

        dialog.add(layout);
        dialog.getFooter().add(closeButton);
        dialog.open();
    }

    private void addNoteSection(VerticalLayout parent, String title, String value) {
        if (value == null || value.trim().isEmpty()) {
            return;
        }

        com.vaadin.flow.component.html.H4 header = new com.vaadin.flow.component.html.H4(title);
        com.vaadin.flow.component.html.Div body = new com.vaadin.flow.component.html.Div();
        body.setText(value);
        body.getStyle()
                .set("white-space", "pre-wrap")
                .set("padding", "0.75rem")
                .set("border", "1px solid var(--lumo-contrast-20pct)")
                .set("border-radius", "8px")
                .set("background", "var(--lumo-contrast-5pct)")
                .set("width", "100%");

        parent.add(header, body);
    }

    //changing date format to yyyy-mm-dd - updated 7022026
    private String formatDateTime(LocalDateTime value) {
        return value == null
                ? ""
                : value.toLocalDate().toString();
    }

    private String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private boolean containsIgnoreCase(String value, String filter) {
        return value != null && value.toLowerCase().contains(filter);
    }

    private Span buildStatusChip(String text) {
        Span chip = new Span(text == null ? "Unknown" : text);
        chip.getStyle()
                .set("display", "inline-block")
                .set("padding", "0.2rem 0.55rem")
                .set("border-radius", "999px")
                .set("font-size", "0.75rem")
                .set("font-weight", "600")
                .set("line-height", "1")
                .set("white-space", "nowrap");

        String value = text == null ? "" : text.toLowerCase();

        if (value.contains("completed")) {
            chip.getStyle().set("background", "#ede7f6").set("color", "#4527a0");
        } else if (value.contains("processed")) {
            chip.getStyle().set("background", "#e8f5e9").set("color", "#1b5e20");
        } else {
            chip.getStyle().set("background", "#eceff1").set("color", "#37474f");
        }

        return chip;
    }

    private String formatEnum(Enum<?> value) {
        return value == null ? "" : value.name().replace("_", " ");
    }
}