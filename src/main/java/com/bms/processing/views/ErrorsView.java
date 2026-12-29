package com.bms.processing.views;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.components.CaseRecordDialog;
import com.bms.processing.components.CaseRecordDialogFactory;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.entity.AuditEventEntity;
import com.bms.processing.service.PatientFileService;
import com.bms.processing.service.DicomConfigService;
import com.bms.processing.service.DicomService;
import com.bms.processing.service.DicomRetrieveService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.components.CaseIssueDialog;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.SecureShareService;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;
import org.springframework.beans.factory.annotation.Value;
import java.util.Comparator;

@PageTitle("Errors")
@PermitAll
@Route(value = "errors", layout = MainLayout.class)
public class ErrorsView extends VerticalLayout {

    private final CaseRecordService caseRecordService;
    private final AuditEventService auditEventService;
    private final Grid<CaseRecordEntity> grid = new Grid<>(CaseRecordEntity.class, false);
    private final TextField searchField = new TextField();
    private final PatientFileService patientFileService;
    private final String baseStoragePath;
    private final DicomConfigService dicomConfigService;
    private final DicomService dicomService;
    private final DicomRetrieveService dicomRetrieveService;
    private final CaseIssueService caseIssueService;
    private final CurrentUserService currentUserService;
    private final SecureShareService secureShareService;
    private final CaseRecordDialogFactory dialogFactory;

    public ErrorsView(
            CaseRecordService caseRecordService,
            AuditEventService auditEventService,
            PatientFileService patientFileService,
            @Value("${prism.files.storage-path}") String baseStoragePath,
            DicomConfigService dicomConfigService,
            DicomService dicomService,
            DicomRetrieveService dicomRetrieveService,
            CaseIssueService caseIssueService,
            CurrentUserService currentUserService,
            SecureShareService secureShareService,
            CaseRecordDialogFactory dialogFactory
    ) {
            this.caseRecordService = caseRecordService;
            this.auditEventService = auditEventService;
            this.patientFileService = patientFileService;
            this.baseStoragePath = baseStoragePath;
            this.dicomConfigService = dicomConfigService;
            this.dicomService = dicomService;
            this.dicomRetrieveService = dicomRetrieveService;
            this.caseIssueService = caseIssueService;
            this.currentUserService = currentUserService;
            this.secureShareService = secureShareService;
        this.dialogFactory = dialogFactory;

        setSizeFull();
        setPadding(true);
        setSpacing(true);

        searchField.setPlaceholder("Search last name, ID, or site");
		searchField.setClearButtonVisible(true);
		searchField.setWidth("420px");
		searchField.addValueChangeListener(event -> refreshErrorsGrid());

        com.bms.processing.components.ui.PageHeader header = com.bms.processing.components.ui.PageHeader.of("Errors");

        configureGrid();
        refreshErrorsGrid();

        grid.addItemClickListener(event ->
                dialogFactory.create(event.getItem(), CaseRecordDialog.Mode.ERRORS, this::refreshErrorsGrid, null).open()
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

        grid.addComponentColumn(record -> buildStatusChip(formatEnum(record.getPatientStatus())))
        .setHeader("Status")
        .setAutoWidth(true);

        // 10202026 no Notes column: the Issue says what needs attention, and every note stays in the patient's Issues tab
        grid.addComponentColumn(record -> {
            var activeIssues = caseIssueService.findActiveByCaseRecord(record);

            if (activeIssues.isEmpty()) {
                return new Span("-");
            }

            CaseIssueEntity issue = activeIssues.get(0);

            Button issueButton = new Button(
                    activeIssues.size() == 1
                            ? issue.getTitle()
                            : issue.getTitle() + " +" + (activeIssues.size() - 1)
            );

            issueButton.addClassName("errors-issue-button");
            issueButton.getElement().setAttribute("title", issue.getTitle());
            issueButton.addClickListener(event ->
                    new CaseIssueDialog(
                            record,
                            issue,
                            caseIssueService,
                            currentUserService,
                            this::refreshErrorsGrid
                    ).open()
            );

            return issueButton;
        })
        .setHeader("Issue")
        .setKey("issue")
        .setWidth("16rem")
        .setFlexGrow(3);

        grid.addComponentColumn(record -> {

        if (record.getPatientStatus() == PatientStatus.UPCOMING
                || record.getPatientStatus() == PatientStatus.VERIFYING) {

            Span waiting = new Span("Resolve from Upcoming");
            waiting.getStyle()
                    .set("font-size", "0.8rem")
                    .set("font-weight", "600")
                    .set("color", "var(--lumo-secondary-text-color)");

            return waiting;
        }

        if (record.getPatientStatus() == PatientStatus.ON_HOLD
                || record.getPatientStatus() == PatientStatus.MISSING_DATA
                || record.getPatientStatus() == PatientStatus.RESCAN_REQUIRED
                || record.getPatientStatus() == PatientStatus.REPORT_CORRECTION_REQUIRED) {

            Button reopenButton = new Button("Return to Processing");
            com.bms.processing.components.ReadOnlyGuard.disableIfReadOnly(reopenButton, currentUserService);

            reopenButton.addClickListener(event -> {
                try {
                    caseRecordService.returnToProcessing(record);
                    refreshErrorsGrid();
                } catch (InvalidWorkflowTransitionException ex) {
                    showError(ex.getMessage());
                }
            });

            return reopenButton;
        }

        return new Span("-");
    }).setHeader("Action").setAutoWidth(true);
    }

    private void refreshErrorsGrid() {
        String filter = searchField.getValue() == null
                ? ""
                : searchField.getValue().trim().toLowerCase();

        grid.setItems(
                caseIssueService.findByStatusWithCaseRecord(CaseIssueStatus.ACTIVE).stream()
                        .map(CaseIssueEntity::getCaseRecord)
                        .filter(java.util.Objects::nonNull)
                        .distinct()
                        .filter(record ->
                                filter.isEmpty()
                                        || containsIgnoreCase(record.getPatientLastName(), filter)
                                        || containsIgnoreCase(record.getPatientFirstName(), filter)
                                        || containsIgnoreCase(record.getPatientId(), filter)
                                        || containsIgnoreCase(record.getSiteName(), filter)
                        )
                        .sorted(
                                Comparator.comparing(
                                        CaseRecordEntity::getImagesReceivedDate,
                                        Comparator.nullsLast(Comparator.naturalOrder())
                                )
                                .thenComparing(
                                        CaseRecordEntity::getPatientLastName,
                                        Comparator.nullsLast(String.CASE_INSENSITIVE_ORDER)
                                )
                        )
                        .toList()
        );
    }

    private String formatEnum(Enum<?> value) {
        return value == null ? "" : value.name().replace("_", " ");
    }

    private String nullSafe(String value) {
        return value == null ? "" : value;
    }

    private boolean containsIgnoreCase(String value, String filter) {
        return value != null && value.toLowerCase().contains(filter);
    }

    /** The status as a theme badge (colours come from the theme, so the dark theme follows). */
    private Span buildStatusChip(String text) {
        String label = text == null ? "Unknown" : text;
        String value = label.toLowerCase();
        Badges.Tone tone = value.contains("error") || value.contains("rescan") || value.contains("correction")
                ? Badges.Tone.ERROR
                : value.contains("hold") || value.contains("missing") ? Badges.Tone.WARNING
                : value.contains("completed") || value.equals("processed") ? Badges.Tone.SUCCESS
                : Badges.Tone.NEUTRAL;

        return Badges.of(label, tone);
    }

    private void showError(String message) {
        com.vaadin.flow.component.notification.Notification.show(
                message,
                3500,
                com.vaadin.flow.component.notification.Notification.Position.MIDDLE
        );
    }

}