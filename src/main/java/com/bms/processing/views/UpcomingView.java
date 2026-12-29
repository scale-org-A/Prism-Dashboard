package com.bms.processing.views;

import com.bms.processing.layouts.MainLayout;
import com.bms.processing.components.IncomingStudyDialog;
import com.bms.processing.components.ProtocolPanel;
import com.bms.processing.service.discovery.IntakeStates;
import com.bms.processing.components.ui.Badges;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.IntakeState;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.service.discovery.IncomingStudyService;
import com.bms.processing.service.discovery.UpcomingIntakeService;
import com.bms.processing.service.protocol.ProtocolValidationService;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.Tabs;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.components.CaseRecordDialog;
import com.bms.processing.components.CaseRecordDialogFactory;
import com.bms.processing.components.SiteDialog;
import com.bms.processing.components.CaseIssueDialog;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.service.SiteService;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.PatientFileService;
import com.bms.processing.service.DicomConfigService;
import com.bms.processing.service.DicomService;
import com.bms.processing.service.DicomRetrieveService;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.NotificationService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.SecureShareService;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.html.Div;
import jakarta.annotation.security.PermitAll;
import org.springframework.beans.factory.annotation.Value;
import java.util.List;
import java.util.Comparator;

@PageTitle("Upcoming")
@PermitAll
@Route(value = "upcoming", layout = MainLayout.class)
public class UpcomingView extends VerticalLayout implements com.vaadin.flow.router.BeforeEnterObserver {

    private final SiteService siteService;
    private final CaseRecordService caseRecordService;
    private final AuditEventService auditEventService;
    private final Grid<UpcomingIntakeService.Item> grid = new Grid<>(UpcomingIntakeService.Item.class, false);

    // 10162026 Phase 2.1: PACS discovery lives here; the states an item can be in are tabs
    private final UpcomingIntakeService intake;
    private final IncomingStudyService incomingStudies;
    private final ProtocolValidationService protocol;
    private final Tabs tabs = new Tabs();
    private final java.util.Map<IntakeState, Tab> stateTabs = new java.util.EnumMap<>(IntakeState.class);
    private Tab allTab;
    private Tab dismissedTab;
    private Tab confirmedTab;
    private java.util.Map<Long, ProtocolValidationService.Summary> protocolSummaries = java.util.Map.of();
    private IntakeState selectedState;
    private final TextField searchField = new TextField();
    private final PatientFileService patientFileService;
    private final String baseStoragePath;
    private final DicomConfigService dicomConfigService;
    private final DicomService dicomService;
    private final DicomRetrieveService dicomRetrieveService;
    private final CaseIssueService caseIssueService;
    private final CurrentUserService currentUserService;
    private final NotificationService notificationService;
    private final SecureShareService secureShareService;
    private final CaseRecordDialogFactory dialogFactory;

    public UpcomingView(
                CaseRecordService caseRecordService,
                SiteService siteService,
                AuditEventService auditEventService,
                PatientFileService patientFileService,
                @Value("${prism.files.storage-path}") String baseStoragePath,
                DicomConfigService dicomConfigService,
                DicomService dicomService,
                DicomRetrieveService dicomRetrieveService,
                CaseIssueService caseIssueService,
                CurrentUserService currentUserService,
                NotificationService notificationService,
                SecureShareService secureShareService,
            CaseRecordDialogFactory dialogFactory,
            UpcomingIntakeService intake,
            IncomingStudyService incomingStudies,
            ProtocolValidationService protocol
    ) {
        this.caseRecordService = caseRecordService;
        this.siteService = siteService;
        this.auditEventService = auditEventService;
        this.patientFileService = patientFileService;
        this.baseStoragePath = baseStoragePath;
        this.dicomConfigService = dicomConfigService;
        this.dicomService = dicomService;
        this.dicomRetrieveService = dicomRetrieveService;
        this.caseIssueService = caseIssueService;
        this.currentUserService = currentUserService;
        this.notificationService = notificationService;
        this.secureShareService = secureShareService;
        this.dialogFactory = dialogFactory;
        this.intake = intake;
        this.incomingStudies = incomingStudies;
        this.protocol = protocol;

        setSizeFull();
        setPadding(true);
        setSpacing(true);

        searchField.setPlaceholder("Search last name, ID, or site");
        searchField.setClearButtonVisible(true);
        searchField.setWidth("420px");
        searchField.addValueChangeListener(event -> refreshUpcomingGrid());

        Button addPatientButton = new Button("Add Patient");
        com.bms.processing.components.ReadOnlyGuard.disableIfReadOnly(addPatientButton, currentUserService);
        addPatientButton.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        addPatientButton.addClickListener(event -> openAddPatientDialog());

        // 10192026 the paragraph that used to sit under the title is the help beside it; the archive-versus-verified rule stays one hover away
        com.bms.processing.components.ui.PageHeader headerRow = com.bms.processing.components.ui.PageHeader.of("Upcoming")
                .help("Cases waiting for images, and studies the archive has reported. A study that exists in the archive is not yet "
                        + "verified: staff confirm the patient, the study and that all images arrived before a case can be marked received.")
                .actions(addPatientButton);

        buildTabs();
        configureGrid();
        refreshUpcomingGrid();

        grid.addItemClickListener(event -> {
                if (event.getItem().record() == null) {
                        openStudy(event.getItem().study());
                        return;
                }

                dialogFactory.create(event.getItem().record(), CaseRecordDialog.Mode.UPCOMING, this::refreshUpcomingGrid, siteService).open();
        });


        tabs.getStyle().set("max-width", "100%");
        tabs.addThemeVariants(com.vaadin.flow.component.tabs.TabsVariant.LUMO_SMALL);

        addClassName("prism-page");
        setPadding(false);

        add(headerRow, tabs, searchField, grid);
        expand(grid);
    }

    /** {@code /upcoming?state=NEEDS_MATCHING} opens that tab; the retired Incoming Studies address and the queue links use it. */
    @Override
    public void beforeEnter(com.vaadin.flow.router.BeforeEnterEvent event) {
        // 10202026 /upcoming?study=<id> is how a notification opens its intake candidate: show the tab it is on and open it
        event.getLocation().getQueryParameters().getParameters().getOrDefault("study", List.of()).stream().findFirst().ifPresent(value -> {
            try {
                long id = Long.parseLong(value.trim());

                incomingStudies.get(id).ifPresentOrElse(study -> {
                    com.bms.processing.model.StudyReviewStatus review = study.getReviewStatus();

                    if (review == com.bms.processing.model.StudyReviewStatus.DISMISSED) {
                        tabs.setSelectedTab(dismissedTab);
                    } else if (review == com.bms.processing.model.StudyReviewStatus.CONFIRMED) {
                        tabs.setSelectedTab(confirmedTab);
                    } else {
                        tabs.setSelectedTab(allTab);
                    }

                    refreshUpcomingGrid();
                    openStudy(study);
                }, () -> com.bms.processing.components.ui.UiFormat.error("That study is no longer available."));
            } catch (NumberFormatException ex) {
                com.bms.processing.components.ui.UiFormat.error("That study link is not valid.");
            } catch (org.springframework.security.access.AccessDeniedException ex) {
                com.bms.processing.components.ui.UiFormat.error("You do not have access to that study.");
            }
        });

        event.getLocation().getQueryParameters().getParameters().getOrDefault("state", List.of()).stream().findFirst().ifPresent(value -> {
            if ("DISMISSED".equalsIgnoreCase(value)) {
                tabs.setSelectedTab(dismissedTab);

                return;
            }

            if ("CONFIRMED".equalsIgnoreCase(value)) {
                tabs.setSelectedTab(confirmedTab);

                return;
            }

            for (IntakeState state : IntakeState.values()) {
                if (state.name().equalsIgnoreCase(value.trim())) {
                    tabs.setSelectedTab(stateTabs.get(state));

                    return;
                }
            }
        });
    }

    private void configureGrid() {
        grid.setSizeFull();
        grid.setWidthFull();
        grid.setMinHeight("22rem");
        grid.addClassName("workflow-grid");

        grid.addThemeVariants(
                GridVariant.LUMO_ROW_STRIPES
        );

        grid.addColumn(UpcomingIntakeService.Item::lastName)
                .setHeader("Patient Last")
                .setAutoWidth(true);

        grid.addColumn(UpcomingIntakeService.Item::firstName)
                .setHeader("Patient First")
                .setAutoWidth(true);

        grid.addColumn(UpcomingIntakeService.Item::patientId)
                .setHeader("Patient ID")
                .setAutoWidth(true);

        grid.addColumn(item -> item.record() == null ? "" : orEmpty(item.record().getSiteName()))
                .setHeader("Site Name")
                .setAutoWidth(true);

        grid.addColumn(item -> {
                    if (item.record() != null) {
                            return item.record().getDateScanned() != null ? item.record().getDateScanned().toString() : "";
                    }

                    return item.study().getStudyDate() != null ? item.study().getStudyDate().toString() : "";
                })
                .setHeader("Date Scanned")
                .setAutoWidth(true);

        // 10162026 Phase 2.1: what the archive has shown for this item, and what staff still have to do about it
        grid.addComponentColumn(this::stateBadge)
                .setHeader("Status")
                .setAutoWidth(true)
                .setKey("state");

        grid.addComponentColumn(item -> studyCell(item))
                .setHeader("Images")
                .setAutoWidth(true);

        // the protocol check of the study (required series found or missing), as the Incoming Studies list showed it
        grid.addComponentColumn(item -> {
                Div cell = new Div();
                ProtocolValidationService.Summary summary = item.study() == null ? null : protocolSummaries.get(item.study().getId());

                if (summary != null) {
                        cell.add(ProtocolPanel.resultBadge(summary.result()));

                        if (summary.accepted()) {
                                cell.add(Badges.of("Accepted", Badges.Tone.INFO, "A person accepted this study despite the result."));
                        }
                }

                return cell;
                })
                .setHeader("Protocol")
                .setAutoWidth(true);

        grid.addColumn(item -> item.record() != null && item.record().getFunder() != null ? item.record().getFunder() : "")
                .setHeader("Funder")
                .setAutoWidth(true);

        grid.addColumn(item -> item.record() == null ? "" : Boolean.TRUE.equals(item.record().getIntakeSheetDone()) ? "Yes" : "No")
                .setHeader("Intake Sheet Done")
                .setAutoWidth(true);

        // new space for issue tag - updated 08172026
        grid.addComponentColumn(item -> {
                        boolean hasActiveIssue = item.record() != null
                                && !caseIssueService.findActiveByCaseRecord(item.record()).isEmpty();

                        Span badge = new Span("Error");
                        badge.setVisible(hasActiveIssue);

                        badge.getStyle()
                                .set("display", "inline-block")
                                .set("padding", "0.2rem 0.55rem")
                                .set("border-radius", "999px")
                                .set("font-size", "0.75rem")
                                .set("font-weight", "700")
                                .set("background", "var(--lumo-error-color-10pct)")
                                .set("color", "var(--lumo-error-text-color)");

                        return badge;
                })
                .setHeader("Issue")
                .setAutoWidth(true);

        // updated 08172026 to account for marked received and mark issue
        grid.addComponentColumn(item -> {
                HorizontalLayout actions = new HorizontalLayout();
                actions.setPadding(false);
                actions.setSpacing(true);

                if (item.study() != null) {
                        Button reviewStudy = new Button(IntakeStates.needsMatching(item.study()) ? "Match study" : "Review study");
                        reviewStudy.addClassName("review-study");
                        reviewStudy.addThemeVariants(ButtonVariant.LUMO_SMALL);
                        reviewStudy.addClickListener(event -> openStudy(item.study()));
                        actions.add(reviewStudy);
                }

                if (item.record() == null) {
                        return actions;
                }

                CaseRecordEntity record = item.record();

                Button markReceivedButton = new Button("Mark Received");
                markReceivedButton.addClassName("mark-received");
                com.bms.processing.components.ReadOnlyGuard.disableIfReadOnly(markReceivedButton, currentUserService);
                markReceivedButton.addThemeVariants(
                        ButtonVariant.LUMO_SMALL,
                        ButtonVariant.LUMO_PRIMARY,
                        ButtonVariant.LUMO_SUCCESS
                );

                // images were found for this case: the study has to be verified first (the service enforces it too)
                boolean mayMarkReceived = item.state() == IntakeState.AWAITING_IMAGES || item.state() == IntakeState.READY;

                if (!mayMarkReceived) {
                        markReceivedButton.setEnabled(false);
                        markReceivedButton.getElement().setAttribute("title",
                                "Verify the patient, the study and the completeness of the images first (Review study).");
                }

                // new mark received button flow here, allows for issue resolution - updated 08172026
                markReceivedButton.addClickListener(event -> {
                        var activeIssues = caseIssueService.findActiveByCaseRecord(record);

                        if (activeIssues.isEmpty()) {
                                try {
                                caseRecordService.markImagesReceived(record);
                                refreshUpcomingGrid();
                                } catch (InvalidWorkflowTransitionException ex) {
                                showError(ex.getMessage());
                                }

                                return;
                        }

                        openResolveIssuesAndMarkReceivedDialog(record, activeIssues);
                });

                Button addIssueButton = new Button("Add Issue");
                com.bms.processing.components.ReadOnlyGuard.disableIfReadOnly(addIssueButton, currentUserService);
                addIssueButton.addThemeVariants(
                        ButtonVariant.LUMO_SMALL,
                        ButtonVariant.LUMO_ERROR
                );

                addIssueButton.addClickListener(event ->
                        new CaseIssueDialog(
                                record,
                                caseIssueService,
                                currentUserService,
                                this::refreshUpcomingGrid
                        ).open()
                );

                actions.add(markReceivedButton, addIssueButton);

                return actions;
                }).setHeader("").setAutoWidth(true);
    }

    /** The state of an item as a badge: colour is never the only signal, the label says it. */
    private Span stateBadge(UpcomingIntakeService.Item item) {
        if (item.isStudyOnly() && item.study().getReviewStatus() == StudyReviewStatus.DISMISSED) {
            return Badges.of("Dismissed study", Badges.Tone.NEUTRAL);
        }

        if (item.isStudyOnly() && item.study().getReviewStatus() == StudyReviewStatus.CONFIRMED) {
            return Badges.of("Confirmed study", Badges.Tone.SUCCESS);
        }

        Span badge = switch (item.state()) {
            case AWAITING_IMAGES -> Badges.of(item.state().label(), Badges.Tone.NEUTRAL);
            case AWAITING_VERIFICATION -> Badges.of(item.state().label(), Badges.Tone.INFO);
            case NEEDS_MATCHING -> Badges.of(item.state().label(), Badges.Tone.WARNING);
            case PROBLEM -> Badges.of(item.state().label(), Badges.Tone.ERROR);
            case READY -> Badges.of(item.state().label(), Badges.Tone.SUCCESS);
        };

        badge.getElement().setAttribute("data-state", item.state().name());

        return badge;
    }

    /** Completeness of the study that most needs attention. A study that merely exists is never shown as complete. */
    private Component studyCell(UpcomingIntakeService.Item item) {
        if (item.study() == null) {
            return new Span("");
        }

        Div cell = new Div(IncomingStudyDialog.completenessBadge(item.study().getCompleteness()));
        Integer count = item.study().getInstanceCount();
        Span images = new Span(" " + (count == null ? "count not reported" : count + " images"));
        images.addClassName("prism-muted");
        cell.add(images);

        return cell;
    }

    private void openStudy(DiscoveredStudyEntity study) {
        // re-read so the dialog shows the current persisted state, not what the grid loaded a while ago
        DiscoveredStudyEntity current = incomingStudies.get(study.getId()).orElse(study);

        new IncomingStudyDialog(current, incomingStudies, protocol, caseRecordService, currentUserService,
                this::refreshUpcomingGrid,
                record -> {
                    // a confirmed study may belong to a case that has moved on, so open it in the dialog for where it is now
                    CaseRecordDialog.Mode mode = switch (record.getPatientStatus() == null ? PatientStatus.UPCOMING : record.getPatientStatus()) {
                        case ACQUIRED, PROCESSING -> CaseRecordDialog.Mode.PROCESSING;
                        case PROCESSED -> CaseRecordDialog.Mode.PROCESSED;
                        case COMPLETED -> CaseRecordDialog.Mode.COMPLETED;
                        case ON_HOLD, MISSING_DATA, RESCAN_REQUIRED, REPORT_CORRECTION_REQUIRED -> CaseRecordDialog.Mode.ERRORS;
                        default -> CaseRecordDialog.Mode.UPCOMING;
                    };

                    dialogFactory.create(record, mode, this::refreshUpcomingGrid, siteService).open();
                }
        ).open();
    }

    private static String orEmpty(String value) {
        return value == null ? "" : value;
    }

    private void refreshUpcomingGrid() {
        String filter = searchField.getValue() == null ? "" : searchField.getValue().trim().toLowerCase();
        UpcomingIntakeService.Overview overview = intake.overview();

        updateTabLabels(overview);

        List<UpcomingIntakeService.Item> items;

        if (dismissedTab != null && tabs.getSelectedTab() == dismissedTab) {
            items = overview.dismissed().stream().map(UpcomingView::studyRow).toList();
        } else if (confirmedTab != null && tabs.getSelectedTab() == confirmedTab) {
            items = overview.confirmed().stream().map(UpcomingView::studyRow).toList();
        } else {
            items = overview.items().stream().filter(i -> selectedState == null || i.state() == selectedState).toList();
        }

        protocolSummaries = protocol.summaryFor(items.stream().filter(i -> i.study() != null).map(i -> i.study().getId()).toList());

        List<UpcomingIntakeService.Item> shown = items.stream()
                .filter(item -> filter.isEmpty()
                        || containsIgnoreCase(item.lastName(), filter)
                        || containsIgnoreCase(item.patientId(), filter)
                        || (item.record() != null && containsIgnoreCase(item.record().getSiteName(), filter))
                        || (item.study() != null && containsIgnoreCase(item.study().getAccessionNumber(), filter)))
                .toList();

        grid.setItems(shown);

        // what the list currently shows, readable by assistive tools and by browser tests (a grid is replaced asynchronously)
        grid.getElement().setAttribute("data-filter", filter);
        grid.getElement().setAttribute("data-rows", String.valueOf(shown.size()));
        grid.getElement().setAttribute("data-tab", tabs.getSelectedTab() == null ? "" : tabs.getSelectedTab().getId().orElse(""));
    }

    /** A study shown on its own (dismissed or confirmed): it has no row of a case to sit on in this list. */
    private static UpcomingIntakeService.Item studyRow(DiscoveredStudyEntity study) {
        return new UpcomingIntakeService.Item(null, study, List.of(study), IntakeState.NEEDS_MATCHING);
    }

    /** One tab per state, each with how many items are in it, so staff see where the work is without opening anything. */
    private void buildTabs() {
        tabs.setId("upcoming-tabs");
        allTab = new Tab("All");
        allTab.setId("tab-all");
        tabs.add(allTab);

        for (IntakeState state : IntakeState.values()) {
            Tab tab = new Tab(state.label());
            tab.setId("tab-" + state.name());
            stateTabs.put(state, tab);
            tabs.add(tab);
        }

        confirmedTab = new Tab("Confirmed studies");
        confirmedTab.setId("tab-CONFIRMED");
        tabs.add(confirmedTab);

        dismissedTab = new Tab("Dismissed studies");
        dismissedTab.setId("tab-DISMISSED");
        tabs.add(dismissedTab);

        tabs.addSelectedChangeListener(event -> {
                Tab selected = tabs.getSelectedTab();
                selectedState = stateTabs.entrySet().stream().filter(e -> e.getValue() == selected).map(java.util.Map.Entry::getKey).findFirst().orElse(null);
                refreshUpcomingGrid();
        });
    }

    private void updateTabLabels(UpcomingIntakeService.Overview overview) {
        allTab.setLabel("All (" + overview.items().size() + ")");

        stateTabs.forEach((state, tab) -> tab.setLabel(state.label() + " (" + overview.counts().getOrDefault(state, 0L) + ")"));
        confirmedTab.setLabel("Confirmed studies (" + overview.confirmed().size() + ")");
        dismissedTab.setLabel("Dismissed studies (" + overview.dismissed().size() + ")");
    }

    private void openEditPatientDialog(CaseRecordEntity record) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Edit Patient");
        dialog.setWidth("900px");
    
        TextField lastName = new TextField("Patient Last");
        lastName.setValue(record.getPatientLastName() != null ? record.getPatientLastName() : "");
    
        TextField firstName = new TextField("Patient First");
        firstName.setValue(record.getPatientFirstName() != null ? record.getPatientFirstName() : "");
    
        TextField patientId = new TextField("Patient ID");
        patientId.setValue(record.getPatientId() != null ? record.getPatientId() : "");
    
        ComboBox<SiteEntity> siteName = new ComboBox<>("Site Name");
        siteName.setItems(siteService.getAllSites());
        siteName.setItemLabelGenerator(SiteEntity::getFacilityName);
        siteName.setWidthFull();
    
        TextField funder = new TextField("Funder");
        funder.setValue(record.getFunder() != null ? record.getFunder() : "");
    
        DatePicker dateOfBirth = new DatePicker("Date of Birth");
        dateOfBirth.setValue(record.getDateOfBirth());
    
        DatePicker dateScanned = new DatePicker("Date Scanned");
        dateScanned.setValue(record.getDateScanned());
    
        Checkbox intakeSheetDone = new Checkbox("Intake Sheet Done");
        intakeSheetDone.setValue(Boolean.TRUE.equals(record.getIntakeSheetDone()));
    
        Checkbox intakeSheetSent = new Checkbox("Intake Sheet Sent");
        intakeSheetSent.setValue(Boolean.TRUE.equals(record.getIntakeSheetSent()));
    
        DatePicker invoiceSentDate = new DatePicker("Invoice Sent Date");
        invoiceSentDate.setValue(record.getInvoiceSentDate());

        boolean canEditInvoice =
                currentUserService.isAdmin()
                || currentUserService.isBms();

        invoiceSentDate.setReadOnly(!canEditInvoice);
    
        FormLayout formLayout = new FormLayout();
        formLayout.setWidthFull();
        formLayout.setResponsiveSteps(
                new FormLayout.ResponsiveStep("0", 1),
                new FormLayout.ResponsiveStep("700px", 2)
        );
    
        formLayout.add(
                lastName, firstName,
                patientId, siteName,
                dateOfBirth, dateScanned,
                funder, intakeSheetDone,
                intakeSheetSent, invoiceSentDate
        );
    
        Button saveButton = new Button("Save");
        saveButton.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
    
        Button cancelButton = new Button("Cancel", e -> dialog.close());
    
        saveButton.addClickListener(event -> {

            if (lastName.getValue().trim().isEmpty()) {
                showError("Last name is required.");
                return;
            }

            record.setPatientLastName(lastName.getValue().trim());
            record.setPatientFirstName(firstName.getValue().trim());
            record.setPatientId(patientId.getValue().trim());
            record.setSiteName(
                    siteName.getValue() != null
                            ? siteName.getValue().getFacilityName()
                            : ""
            );
            record.setDateOfBirth(dateOfBirth.getValue());
            record.setDateScanned(dateScanned.getValue());
            record.setFunder(funder.getValue().trim());
            record.setIntakeSheetDone(intakeSheetDone.getValue());
            record.setIntakeSheetSent(intakeSheetSent.getValue());
    
            try {
                caseRecordService.updateUpcomingCaseDetails(record);

                if (canEditInvoice) {
                        caseRecordService.updateInvoiceSentDate(
                                record,
                                invoiceSentDate.getValue(),
                                currentUserService.getUsername()
                        );
                }

                refreshUpcomingGrid();
                dialog.close();
            } catch (InvalidWorkflowTransitionException ex) {
                showError(ex.getMessage());
            }
        });
    
        dialog.add(formLayout);
        dialog.getFooter().add(cancelButton, saveButton);
        dialog.open();
    }


    private void openAddPatientDialog() {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Add Patient");
        dialog.setWidth("900px");

        TextField lastName = new TextField("Patient Last");
        TextField firstName = new TextField("Patient First");
        TextField patientId = new TextField("Patient ID");
        
        ComboBox<SiteEntity> siteName = new ComboBox<>("Site Name");
        siteName.setItems(siteService.getAllSites());
        siteName.setItemLabelGenerator(site ->
                site.getId() == null ? "+ Add new site" : site.getFacilityName()
        );
        siteName.setWidthFull();

        SiteEntity addNewSiteOption = new SiteEntity();
        addNewSiteOption.setFacilityName("+ Add new site");

        siteName.setItems(
                java.util.stream.Stream.concat(
                        siteService.getAllSites().stream(),
                        java.util.stream.Stream.of(addNewSiteOption)
                ).toList()
        );

        siteName.addValueChangeListener(event -> {
            SiteEntity selected = event.getValue();
            if (selected != null && selected.getId() == null) {
                siteName.clear();

                new SiteDialog(
                        siteService,
                        newSite -> {
                            siteName.setItems(
                                    java.util.stream.Stream.concat(
                                            siteService.getAllSites().stream(),
                                            java.util.stream.Stream.of(addNewSiteOption)
                                    ).toList()
                            );
                            siteName.setValue(newSite);
                        }
                ).open();
            }
        });

        TextField funder = new TextField("Funder");

        DatePicker dateOfBirth = new DatePicker("Date of Birth");
        DatePicker dateScanned = new DatePicker("Date Scanned");

        Checkbox intakeSheetDone = new Checkbox("Intake Sheet Done");
        Checkbox intakeSheetSent = new Checkbox("Intake Sheet Sent");

        FormLayout formLayout = new FormLayout();
        formLayout.setWidthFull();
        formLayout.setResponsiveSteps(
                new FormLayout.ResponsiveStep("0", 1),
                new FormLayout.ResponsiveStep("700px", 2)
        );

        formLayout.add(
                lastName, firstName,
                patientId, siteName,
                dateOfBirth, dateScanned,
                funder, intakeSheetDone,
                intakeSheetSent
        );

        Button saveButton = new Button("Save");
        saveButton.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        Button cancelButton = new Button("Cancel", e -> dialog.close());

        saveButton.addClickListener(event -> {
            try {
                if (lastName.getValue().trim().isEmpty()) {
                    showError("Last name is required.");
                    return;
                }

                CaseRecordEntity record = new CaseRecordEntity();
                record.setPatientLastName(lastName.getValue().trim());
                record.setPatientFirstName(firstName.getValue().trim());
                record.setPatientId(patientId.getValue().trim());
                record.setSiteName(
                        siteName.getValue() != null
                                ? siteName.getValue().getFacilityName()
                                : ""
                );
                record.setOwnerGroup("UNASSIGNED");
                record.setDateOfBirth(dateOfBirth.getValue());
                record.setDateScanned(dateScanned.getValue());
                record.setFunder(funder.getValue().trim());
                record.setIntakeSheetDone(intakeSheetDone.getValue());
                record.setIntakeSheetSent(intakeSheetSent.getValue());
                record.setPatientStatus(PatientStatus.UPCOMING);

                caseRecordService.createUpcomingCase(record);

                refreshUpcomingGrid();
                dialog.close();
            } catch (InvalidWorkflowTransitionException ex) {
                showError(ex.getMessage());
            }
        });

        dialog.add(formLayout);
        dialog.getFooter().add(cancelButton, saveButton);
        dialog.open();
    }

    private void openResolveIssuesAndMarkReceivedDialog(
                CaseRecordEntity record,
                List<CaseIssueEntity> activeIssues
        ) {
                Dialog dialog = new Dialog();
                dialog.setHeaderTitle("Outstanding Issues");
                dialog.setWidth("600px");

                Span warning = new Span(
                        activeIssues.size() == 1
                                ? "This case has 1 outstanding issue. Confirm that it has been resolved before marking images received."
                                : "This case has " + activeIssues.size()
                                        + " outstanding issues. Confirm that they have been resolved before marking images received."
                );

                VerticalLayout issueList = new VerticalLayout();
                issueList.setPadding(false);
                issueList.setSpacing(true);
                issueList.setWidthFull();

                for (CaseIssueEntity issue : activeIssues) {
                        Div issueCard = new Div();
                        issueCard.setWidthFull();

                        Span title = new Span(issue.getTitle());
                        title.getStyle().set("font-weight", "600");

                        Div description = new Div();
                        description.setText(issue.getDescription());
                        description.getStyle()
                                .set("white-space", "pre-wrap")
                                .set("margin-top", "0.25rem");

                        issueCard.add(title, description);

                        issueCard.getStyle()
                                .set("padding", "0.75rem")
                                .set("border", "1px solid var(--lumo-contrast-20pct)")
                                .set("border-radius", "8px");

                        issueList.add(issueCard);
                }

                Button cancelButton = new Button("Cancel", event -> dialog.close());

                Button resolveButton = new Button("Resolve Issues & Mark Received");
                resolveButton.addThemeVariants(
                        ButtonVariant.LUMO_PRIMARY,
                        ButtonVariant.LUMO_SUCCESS
                );

                resolveButton.addClickListener(event -> {
                        
                        try {
                        String username = currentUserService.getUsername();

                        caseRecordService.resolveIssuesAndMarkImagesReceived(
                                record,
                                username
                        );

                        dialog.close();
                        refreshUpcomingGrid();

                        } catch (InvalidWorkflowTransitionException ex) {
                        showError(ex.getMessage());
                        }
                });

                VerticalLayout content = new VerticalLayout(
                        warning,
                        issueList
                );
                content.setPadding(false);
                content.setSpacing(true);
                content.setWidthFull();

                dialog.add(content);
                dialog.getFooter().add(cancelButton, resolveButton);
                dialog.open();
        }

    private void showError(String message) {
        com.vaadin.flow.component.notification.Notification.show(
                message,
                3500,
                com.vaadin.flow.component.notification.Notification.Position.MIDDLE
        );
    }

    private boolean containsIgnoreCase(String value, String filter) {
        return value != null && value.toLowerCase().contains(filter);
    }

}