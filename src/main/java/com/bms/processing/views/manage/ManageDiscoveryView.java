package com.bms.processing.views.manage;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.StudyMatchingRuleEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.QidoAuthType;
import com.bms.processing.service.discovery.DiscoveryEndpointService;
import com.bms.processing.service.discovery.StudyDiscoveryService.PollOutcome;
import com.bms.processing.service.discovery.StudyDiscoveryService.ProbeResult;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;

/**
 * Archive discovery settings. SYSTEM_ADMIN only: the route is restricted here and every service call is checked again
 * in {@link DiscoveryEndpointService}. Discovery only ever queries an archive; it never writes to one.
 */
@PageTitle("Study Discovery")
@RolesAllowed("SYSTEM_ADMIN")
@Route(value = "manage/discovery", layout = MainLayout.class)
public class ManageDiscoveryView extends VerticalLayout {

    private final DiscoveryEndpointService service;
    private final Grid<DicomDiscoveryEndpointEntity> grid = new Grid<>(DicomDiscoveryEndpointEntity.class, false);

    public ManageDiscoveryView(DiscoveryEndpointService service) {
        this.service = service;

        setSizeFull();
        setPadding(true);
        setSpacing(true);


        Button add = new Button("Add archive", event -> openForm(new DicomDiscoveryEndpointEntity()));
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        Button rules = new Button("Matching rules…", event -> openRules(null, "all archives"));

        // 10192026 the paragraph under the title is the help beside it; how archives are polled and that credentials are never stored stay one hover away
        com.bms.processing.components.ui.PageHeader header = com.bms.processing.components.ui.PageHeader.of("Study Discovery")
                .help("Archives are polled read-only (DICOMweb QIDO-RS first, Study Root C-FIND as fallback). "
                        + "New endpoints start disabled. Credentials are never stored: give the name of a server environment variable.")
                .actions(add, rules);

        configureGrid();
        add(header, grid);
        expand(grid);
        reload();
    }

    private void configureGrid() {
        grid.setSizeFull();
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);

        grid.addColumn(DicomDiscoveryEndpointEntity::getName).setHeader("Name").setAutoWidth(true);
        grid.addColumn(e -> UiFormat.orDash(e.getSiteName())).setHeader("Site").setAutoWidth(true);
        grid.addColumn(e -> e.getMethod().name().replace("_", " ")).setHeader("Method").setAutoWidth(true);
        grid.addComponentColumn(e -> e.isEnabled() ? Badges.of("Enabled", Tone.SUCCESS) : Badges.of("Disabled", Tone.NEUTRAL))
                .setHeader("State").setAutoWidth(true);
        grid.addColumn(e -> e.getPollIntervalSeconds() + " s").setHeader("Interval").setAutoWidth(true);
        grid.addColumn(e -> UiFormat.ago(e.getLastSuccessAt(), Instant.now())).setHeader("Last success").setAutoWidth(true);
        grid.addComponentColumn(e -> {
            if (e.getLastErrorType() == null) {
                return e.getLastSuccessAt() == null ? Badges.of("Not polled yet", Tone.NEUTRAL) : Badges.of("OK", Tone.SUCCESS);
            }

            return Badges.of(e.getLastErrorType() + (e.getConsecutiveFailures() > 0 ? " ×" + e.getConsecutiveFailures() : ""), Tone.ERROR);
        }).setHeader("Last result").setAutoWidth(true);
        grid.addColumn(e -> e.getCheckpointDate() == null ? "—" : e.getCheckpointDate().toString()).setHeader("Checkpoint").setAutoWidth(true);
        grid.addColumn(e -> UiFormat.orDash(e.getLastMethodUsed())).setHeader("Method used").setAutoWidth(true);

        grid.addComponentColumn(e -> {
            Button edit = new Button("Edit", event -> openForm(e));
            Button poll = new Button("Poll now", event -> pollNow(e));
            poll.setEnabled(e.isEnabled());
            Button rules = new Button("Rules", event -> openRules(e.getId(), e.getName()));

            for (Button b : List.of(edit, poll, rules)) {
                b.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            }

            return new HorizontalLayout(edit, poll, rules);
        }).setHeader("").setAutoWidth(true);
    }

    private void reload() {
        grid.setItems(service.findAll());
    }

    private void pollNow(DicomDiscoveryEndpointEntity endpoint) {
        PollOutcome outcome = service.pollNow(endpoint.getId());

        if (outcome.success()) {
            UiFormat.success(outcome.message());
        } else {
            UiFormat.error(outcome.message());
        }

        reload();
    }

    // ------------------------------------------------------------------ endpoint form

    private void openForm(DicomDiscoveryEndpointEntity endpoint) {
        boolean isNew = endpoint.getId() == null;

        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(isNew ? "Add archive" : "Edit archive");
        dialog.setWidth("760px");
        dialog.setMaxWidth("96vw");

        TextField name = new TextField("Name");
        name.setValue(nullToEmpty(endpoint.getName()));

        ComboBox<String> site = new ComboBox<>("Site");
        site.setItems(service.siteNames());
        site.setAllowCustomValue(false);
        site.setClearButtonVisible(true);
        site.setValue(endpoint.getSiteName());

        Checkbox enabled = new Checkbox("Enabled (poll this archive)");
        enabled.setValue(endpoint.isEnabled());

        // 10162026 Phase 2.1: a study no case accounts for may become an Upcoming case (staff still verify it before images are received)
        Checkbox autoCreate = new Checkbox("Create an Upcoming case for a study no case accounts for");
        autoCreate.setId("endpoint-auto-create");
        autoCreate.setValue(endpoint.isAutoCreateCases());
        autoCreate.getElement().setAttribute("title", "The new case is not marked received: staff verify the patient, the study and the images first. Studies that share an identifier with an existing case are never turned into cases automatically.");

        Select<DiscoveryMethod> method = new Select<>();
        method.setLabel("Method");
        method.setItems(DiscoveryMethod.values());
        method.setItemLabelGenerator(m -> switch (m) {
            case QIDO_THEN_CFIND -> "DICOMweb, then C-FIND as fallback";
            case QIDO_ONLY -> "DICOMweb (QIDO-RS) only";
            case CFIND_ONLY -> "C-FIND only";
        });
        method.setValue(endpoint.getMethod());

        TextField url = new TextField("DICOMweb base URL");
        url.setHelperText("For example https://archive.example/dcm4chee-arc/aets/MAIN/rs (no credentials, no query).");
        url.setValue(nullToEmpty(endpoint.getQidoBaseUrl()));

        Select<QidoAuthType> auth = new Select<>();
        auth.setLabel("Authentication");
        auth.setItems(QidoAuthType.values());
        auth.setValue(endpoint.getQidoAuthType());

        TextField credential = new TextField("Credential variable name");
        credential.setHelperText("Name only, starting with PRISM_DISCOVERY_. Basic: the variable holds user:password; Bearer: the token.");
        credential.setValue(nullToEmpty(endpoint.getQidoCredentialEnv()));

        ComboBox<DicomConfigEntity> config = new ComboBox<>("DICOM configuration for C-FIND");
        List<DicomConfigEntity> configs = service.dicomConfigurations();
        config.setItems(configs);
        config.setItemLabelGenerator(c -> c.getConfigName() + " (" + c.getRemoteAeTitle() + ")");
        config.setClearButtonVisible(true);
        configs.stream().filter(c -> c.getId().equals(endpoint.getDicomConfigId())).findFirst().ifPresent(config::setValue);

        IntegerField interval = integer("Poll interval (seconds)", endpoint.getPollIntervalSeconds());
        IntegerField lookback = integer("First-run look-back (days)", endpoint.getLookbackDays());
        IntegerField catchup = integer("Longest catch-up after an outage (days)", endpoint.getMaxCatchupDays());
        IntegerField pageSize = integer("Page size", endpoint.getPageSize());
        IntegerField maxPages = integer("Maximum pages per cycle", endpoint.getMaxPagesPerCycle());
        IntegerField quiet = integer("Quiet period before \"stable\" (seconds)", endpoint.getQuietPeriodSeconds());
        IntegerField stablePolls = integer("Unchanged polls before \"stable\"", endpoint.getRequiredStablePolls());
        IntegerField maxStab = integer("Report incomplete after (hours still changing)", endpoint.getMaxStabilizationHours());
        IntegerField timeout = integer("Request timeout (seconds)", endpoint.getRequestTimeoutSeconds());

        TextField modality = new TextField("Modality filter");
        modality.setHelperText("Optional, for example MR.");
        modality.setValue(nullToEmpty(endpoint.getModalityFilter()));

        FormLayout form = new FormLayout(name, site, enabled, autoCreate, method, url, auth, credential, config,
                interval, lookback, catchup, pageSize, maxPages, quiet, stablePolls, maxStab, timeout, modality);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("560px", 2));
        form.setColspan(url, 2);

        Div messages = new Div();
        messages.getStyle().set("margin-top", "0.5rem");

        Runnable collect = () -> {
            endpoint.setName(name.getValue());
            endpoint.setSiteName(site.getValue());
            endpoint.setEnabled(enabled.getValue());
            endpoint.setAutoCreateCases(autoCreate.getValue());
            endpoint.setMethod(method.getValue());
            endpoint.setQidoBaseUrl(blankToNull(url.getValue()));
            endpoint.setQidoAuthType(auth.getValue() == null ? QidoAuthType.NONE : auth.getValue());
            endpoint.setQidoCredentialEnv(blankToNull(credential.getValue()));
            endpoint.setDicomConfigId(config.getValue() == null ? null : config.getValue().getId());
            endpoint.setPollIntervalSeconds(value(interval));
            endpoint.setLookbackDays(value(lookback));
            endpoint.setMaxCatchupDays(value(catchup));
            endpoint.setPageSize(value(pageSize));
            endpoint.setMaxPagesPerCycle(value(maxPages));
            endpoint.setQuietPeriodSeconds(value(quiet));
            endpoint.setRequiredStablePolls(value(stablePolls));
            endpoint.setMaxStabilizationHours(value(maxStab));
            endpoint.setRequestTimeoutSeconds(value(timeout));
            endpoint.setModalityFilter(blankToNull(modality.getValue()));
        };

        Button test = new Button("Test connection", event -> {
            collect.run();
            messages.removeAll();
            ProbeResult result = service.testConnection(endpoint);
            Span line = new Span((result.success() ? "Reachable. " : "Not reachable. ") + result.detail());
            line.getStyle().set("color", result.success() ? "var(--lumo-success-text-color)" : "var(--lumo-error-text-color)");
            messages.add(line);
        });

        Button save = new Button("Save", event -> {
            collect.run();
            messages.removeAll();

            List<String> problems = service.validate(endpoint);

            if (!problems.isEmpty()) {
                problems.forEach(p -> {
                    Div item = new Div(new Span(p));
                    item.getStyle().set("color", "var(--lumo-error-text-color)");
                    messages.add(item);
                });
                return;
            }

            try {
                service.save(endpoint);
                UiFormat.success("Archive saved.");
                dialog.close();
                reload();
            } catch (IllegalArgumentException | AccessDeniedException ex) {
                UiFormat.error(ex instanceof AccessDeniedException ? "You are not authorized to do that." : ex.getMessage());
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(new VerticalLayout(form, messages));
        dialog.getFooter().add(test, new Button("Cancel", event -> dialog.close()), save);
        dialog.open();
    }

    // ------------------------------------------------------------------ matching rules

    private void openRules(Long endpointId, String label) {
        StudyMatchingRuleEntity rule = service.matchingRules(endpointId);
        rule.setEndpointId(endpointId);

        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Matching rules: " + label);
        dialog.setWidth("640px");

        Span explain = new Span("Evidence adds up to a confidence score. A single case with no conflicts at or above the automatic threshold "
                + "is shown as Matched; everything else needs review. Nothing is ever linked without a person confirming it.");
        explain.getStyle().set("color", "var(--lumo-secondary-text-color)");

        IntegerField patientId = integer("Weight: patient ID", rule.getWeightPatientId());
        IntegerField accession = integer("Weight: accession number", rule.getWeightAccession());
        IntegerField birth = integer("Weight: birth date", rule.getWeightBirthDate());
        IntegerField nameW = integer("Weight: name", rule.getWeightName());
        IntegerField sex = integer("Weight: sex", rule.getWeightSex());
        IntegerField date = integer("Weight: study near expected scan date", rule.getWeightStudyDate());
        IntegerField siteW = integer("Weight: same site", rule.getWeightSite());
        IntegerField auto = integer("Automatic threshold", rule.getAutoThreshold());
        IntegerField review = integer("Review threshold", rule.getReviewThreshold());
        IntegerField margin = integer("Margin over the runner-up", rule.getMargin());
        IntegerField window = integer("Date window (days)", rule.getDateWindowDays());

        FormLayout form = new FormLayout(patientId, accession, birth, nameW, sex, date, siteW, window, auto, review, margin);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("480px", 2));

        Button save = new Button("Save", event -> {
            rule.setWeightPatientId(value(patientId));
            rule.setWeightAccession(value(accession));
            rule.setWeightBirthDate(value(birth));
            rule.setWeightName(value(nameW));
            rule.setWeightSex(value(sex));
            rule.setWeightStudyDate(value(date));
            rule.setWeightSite(value(siteW));
            rule.setAutoThreshold(value(auto));
            rule.setReviewThreshold(value(review));
            rule.setMargin(value(margin));
            rule.setDateWindowDays(value(window));

            try {
                service.saveMatchingRules(rule);
                UiFormat.success("Matching rules saved.");
                dialog.close();
            } catch (IllegalArgumentException ex) {
                UiFormat.error(ex.getMessage());
            } catch (AccessDeniedException ex) {
                UiFormat.error("You are not authorized to do that.");
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(new VerticalLayout(explain, form));
        dialog.getFooter().add(new Button("Cancel", event -> dialog.close()), save);
        dialog.open();
    }

    // ------------------------------------------------------------------ helpers

    private static IntegerField integer(String label, int value) {
        IntegerField field = new IntegerField(label);
        field.setValue(value);
        field.setStepButtonsVisible(true);
        return field;
    }

    private static int value(IntegerField field) {
        return field.getValue() == null ? 0 : field.getValue();
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
