package com.bms.processing.views.manage;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.ProtocolAttribute;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.service.protocol.ProtocolRuleSelector;
import com.bms.processing.service.protocol.ProtocolRuleService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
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

/**
 * Protocol rules: which series a study of a given kind must contain. ADMIN manages rules for a site, SYSTEM_ADMIN rules for
 * every site; the route only lets those roles in and {@link ProtocolRuleService} checks every change again.
 */
@PageTitle("Protocol Rules")
@RolesAllowed({"ADMIN", "SYSTEM_ADMIN"})
@Route(value = "manage/protocols", layout = MainLayout.class)
public class ManageProtocolsView extends VerticalLayout {

    private final ProtocolRuleService service;
    private final Grid<ProtocolRuleEntity> grid = new Grid<>(ProtocolRuleEntity.class, false);

    public ManageProtocolsView(ProtocolRuleService service, com.bms.processing.config.FeatureFlags features) {
        this.service = service;

        // 10182026: switched off while the feature is under development; ProtocolRulesRouteGuard answers "not found" first
        if (!features.protocolRulesEnabled()) {
            return;
        }

        setSizeFull();
        setPadding(true);


        Button add = new Button("Add rule", e -> openRule(new ProtocolRuleEntity()));
        add.setId("protocol-rule-add");
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        grid.setId("protocol-rules-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        grid.addColumn(ProtocolRuleEntity::getName).setHeader("Rule").setAutoWidth(true);
        grid.addColumn(ProtocolRuleSelector::describe).setHeader("Applies to").setAutoWidth(true).setFlexGrow(2);
        grid.addColumn(r -> service.requirements(r.getId()).size()).setHeader("Requirements").setAutoWidth(true);
        grid.addColumn(r -> "v" + r.getVersion()).setHeader("Version").setAutoWidth(true);
        grid.addComponentColumn(r -> r.isEnabled() ? Badges.of("On", Tone.SUCCESS) : Badges.of("Off", Tone.NEUTRAL)).setHeader("State").setAutoWidth(true);
        grid.addColumn(r -> UiFormat.dateTime(r.getUpdatedAt()) + (r.getUpdatedBy() == null ? "" : " by " + r.getUpdatedBy())).setHeader("Changed").setAutoWidth(true);
        grid.addComponentColumn(r -> {
            Button edit = new Button("Edit", e -> openRule(r));
            edit.addThemeVariants(ButtonVariant.LUMO_SMALL);
            edit.addClassName("protocol-rule-edit");

            return edit;
        }).setHeader("").setAutoWidth(true).setFlexGrow(0);

        add(com.bms.processing.components.ui.PageHeader.of("Protocol Rules")
                .help("A rule lists the series a kind of study must contain. A requirement matches a series attribute with a wildcard "
                        + "(* for any run of characters, ? for one character; not case sensitive). A match means a series with that name was "
                        + "reported by the archive; it does not prove the acquisition parameters. Exam type is taken from the study description. "
                        + "When several rules fit a study the most specific one is used.")
                .actions(add), grid);
        expand(grid);
        reload();
    }

    private void reload() {
        grid.setItems(service.rules());
    }

    // ------------------------------------------------------------------ rule

    private void openRule(ProtocolRuleEntity rule) {
        boolean isNew = rule.getId() == null;
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(isNew ? "Add protocol rule" : "Protocol rule: " + rule.getName());
        dialog.setWidth("820px");
        dialog.setMaxWidth("96vw");

        TextField name = new TextField("Name");
        name.setValue(rule.getName() == null ? "" : rule.getName());
        name.setMaxLength(120);

        Checkbox enabled = new Checkbox("Enabled", rule.isEnabled());

        TextField site = new TextField("Site (empty: every site)");
        site.setValue(rule.getSiteName() == null ? "" : rule.getSiteName());
        site.setHelperText("Rules for every site need a system administrator.");

        TextField modality = new TextField("Modality (empty: any)");
        modality.setValue(rule.getModality() == null ? "" : rule.getModality());
        modality.setHelperText("For example MR or CT.");

        TextField description = new TextField("Study description like (empty: any)");
        description.setValue(rule.getStudyDescriptionPattern() == null ? "" : rule.getStudyDescriptionPattern());
        description.setHelperText("Wildcards * and ?, for example MRI BRAIN*");

        IntegerField minSeries = new IntegerField("Fewest series (optional)");
        minSeries.setValue(rule.getMinSeries());
        minSeries.setMin(0);

        IntegerField maxSeries = new IntegerField("Most series (optional)");
        maxSeries.setValue(rule.getMaxSeries());
        maxSeries.setMin(0);

        Checkbox unexpected = new Checkbox("Warn about series that match no requirement", rule.isFlagUnexpected());

        FormLayout form = new FormLayout(name, enabled, site, modality, description, minSeries, maxSeries, unexpected);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("600px", 2));

        Button save = new Button(isNew ? "Save rule" : "Save changes", e -> guarded(() -> {
            rule.setName(name.getValue());
            rule.setEnabled(enabled.getValue());
            rule.setSiteName(site.getValue());
            rule.setModality(modality.getValue());
            rule.setStudyDescriptionPattern(description.getValue());
            rule.setMinSeries(minSeries.getValue());
            rule.setMaxSeries(maxSeries.getValue());
            rule.setFlagUnexpected(unexpected.getValue());

            ProtocolRuleEntity saved = service.saveRule(rule);
            dialog.close();
            reload();
            UiFormat.success(isNew ? "Rule saved. Add its requirements next." : "Rule saved.");

            if (isNew) {
                openRule(saved);
            }
        }));
        save.setId("protocol-rule-save");
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(form);

        if (!isNew) {
            dialog.add(requirementsSection(rule));

            Button delete = new Button("Delete rule", e -> confirmDelete(rule, dialog));
            delete.addThemeVariants(ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_TERTIARY);
            delete.setId("protocol-rule-delete");
            dialog.getFooter().add(delete);
        }

        dialog.getFooter().add(new Button("Close", e -> dialog.close()), save);
        dialog.open();
    }

    private void confirmDelete(ProtocolRuleEntity rule, Dialog parent) {
        Dialog confirm = new Dialog();
        confirm.setHeaderTitle("Delete rule '" + rule.getName() + "'?");
        confirm.add(new Span("Results the rule already produced are kept, with its name and version. Case issues raised by those results "
                + "stay open until someone resolves them."));

        Button yes = new Button("Delete", e -> guarded(() -> {
            service.deleteRule(rule.getId());
            confirm.close();
            parent.close();
            reload();
            UiFormat.success("Rule deleted.");
        }));
        yes.addThemeVariants(ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_PRIMARY);
        yes.setId("protocol-rule-delete-confirm");

        confirm.getFooter().add(new Button("Cancel", e -> confirm.close()), yes);
        confirm.open();
    }

    // ------------------------------------------------------------------ requirements

    private VerticalLayout requirementsSection(ProtocolRuleEntity rule) {
        VerticalLayout box = new VerticalLayout();
        box.setPadding(false);

        Grid<ProtocolRequirementEntity> lines = new Grid<>(ProtocolRequirementEntity.class, false);
        lines.setId("protocol-requirements-grid");
        lines.addThemeVariants(GridVariant.LUMO_COMPACT, GridVariant.LUMO_ROW_STRIPES);
        lines.setAllRowsVisible(true);
        lines.addColumn(ProtocolRequirementEntity::getName).setHeader("Requirement").setAutoWidth(true);
        lines.addColumn(r -> r.getAttribute().label() + " like \"" + r.getPattern() + "\"").setHeader("Series that match").setAutoWidth(true).setFlexGrow(2);
        lines.addColumn(r -> r.getMaxCount() == null ? "at least " + r.getMinCount() : r.getMinCount() + " to " + r.getMaxCount()).setHeader("How many").setAutoWidth(true);
        lines.addComponentColumn(r -> r.getSeverity() == RequirementSeverity.BLOCKING ? Badges.of("Blocking", Tone.ERROR) : Badges.of("Advisory", Tone.WARNING))
                .setHeader("If not met").setAutoWidth(true);
        lines.addComponentColumn(r -> {
            Button edit = new Button("Edit", e -> openRequirement(rule, r, lines));
            edit.addThemeVariants(ButtonVariant.LUMO_SMALL);
            Button remove = new Button("Remove", e -> guarded(() -> {
                service.deleteRequirement(r.getId());
                lines.setItems(service.requirements(rule.getId()));
                reload();
            }));
            remove.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_TERTIARY);
            remove.addClassName("protocol-req-remove");

            return new HorizontalLayout(edit, remove);
        }).setHeader("").setAutoWidth(true).setFlexGrow(0);
        lines.setItems(service.requirements(rule.getId()));

        Button add = new Button("Add requirement", e -> {
            ProtocolRequirementEntity fresh = new ProtocolRequirementEntity();
            fresh.setRuleId(rule.getId());
            openRequirement(rule, fresh, lines);
        });
        add.setId("protocol-req-add");
        add.addThemeVariants(ButtonVariant.LUMO_SMALL);

        Span heading = new Span("Requirements");
        heading.getStyle().set("font-weight", "600");
        box.add(heading, lines, add);

        return box;
    }

    private void openRequirement(ProtocolRuleEntity rule, ProtocolRequirementEntity requirement, Grid<ProtocolRequirementEntity> lines) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(requirement.getId() == null ? "Add requirement" : "Edit requirement");
        dialog.setWidth("560px");

        TextField name = new TextField("Name");
        name.setValue(requirement.getName() == null ? "" : requirement.getName());
        name.setMaxLength(120);

        Select<ProtocolAttribute> attribute = new Select<>();
        attribute.setLabel("Look at");
        attribute.setItems(ProtocolAttribute.values());
        attribute.setItemLabelGenerator(ProtocolAttribute::label);
        attribute.setValue(requirement.getAttribute());

        TextField pattern = new TextField("Must match");
        pattern.setValue(requirement.getPattern() == null ? "" : requirement.getPattern());
        pattern.setHelperText("Wildcards * and ?, not case sensitive. For example *MPRAGE*");
        pattern.setMaxLength(200);

        IntegerField min = new IntegerField("At least");
        min.setValue(requirement.getMinCount());
        min.setMin(0);
        min.setStepButtonsVisible(true);

        IntegerField max = new IntegerField("At most (optional)");
        max.setValue(requirement.getMaxCount());
        max.setMin(0);

        Select<RequirementSeverity> severity = new Select<>();
        severity.setLabel("If not met");
        severity.setItems(RequirementSeverity.values());
        severity.setItemLabelGenerator(s -> s == RequirementSeverity.BLOCKING ? "The study fails (blocking)" : "Only a warning (advisory)");
        severity.setValue(requirement.getSeverity());

        FormLayout form = new FormLayout(name, attribute, pattern, min, max, severity);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1));

        Button save = new Button("Save requirement", e -> guarded(() -> {
            requirement.setName(name.getValue());
            requirement.setAttribute(attribute.getValue());
            requirement.setPattern(pattern.getValue());
            requirement.setMinCount(min.getValue() == null ? 0 : min.getValue());
            requirement.setMaxCount(max.getValue());
            requirement.setSeverity(severity.getValue());
            service.saveRequirement(requirement);
            dialog.close();
            lines.setItems(service.requirements(rule.getId()));
            reload();
            UiFormat.success("Requirement saved.");
        }));
        save.setId("protocol-req-save");
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(form);
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), save);
        dialog.open();
    }

    // ------------------------------------------------------------------ helpers

    private void guarded(Runnable action) {
        try {
            action.run();
        } catch (AccessDeniedException ex) {
            UiFormat.error(ex.getMessage() == null || ex.getMessage().equals("Access Denied") ? "You are not allowed to do that." : ex.getMessage());
        } catch (IllegalArgumentException ex) {
            UiFormat.error(ex.getMessage());
        }
    }
}
