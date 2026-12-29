package com.bms.processing.views.manage;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.BusinessCalendarEntity;
import com.bms.processing.entity.BusinessCalendarHolidayEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.Vendor;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.sla.SlaConfigurationService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.tabs.Tab;
import com.vaadin.flow.component.tabs.TabSheet;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.timepicker.TimePicker;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalTime;
import java.util.List;

/**
 * SLA targets and business calendars. Policies for a site or an organization can be managed by administrators; global
 * policies and the business calendars are system-administrator only. The service enforces this; the screen merely hides
 * what the signed-in user cannot do.
 */
@PageTitle("SLA Policies")
@RolesAllowed({"ADMIN", "SYSTEM_ADMIN"})
@Route(value = "manage/sla", layout = MainLayout.class)
public class ManageSlaView extends VerticalLayout {

    private final SlaConfigurationService service;
    private final CurrentUserService currentUser;

    private final Grid<SlaPolicyEntity> policyGrid = new Grid<>(SlaPolicyEntity.class, false);
    private final Grid<BusinessCalendarEntity> calendarGrid = new Grid<>(BusinessCalendarEntity.class, false);

    public ManageSlaView(SlaConfigurationService service, CurrentUserService currentUser) {
        this.service = service;
        this.currentUser = currentUser;

        setSizeFull();
        setPadding(true);


        TabSheet tabs = new TabSheet();
        tabs.setSizeFull();
        tabs.add(new Tab("Policies"), policiesTab());
        tabs.add(new Tab("Business calendars"), calendarsTab());

        add(com.bms.processing.components.ui.PageHeader.of("SLA Policies")
                .help("A target is the time a case may spend in a stage. The most specific policy applies (site, then organization, then global). "
                        + "A stage with no policy is never judged overdue."), tabs);
        expand(tabs);
    }

    // ------------------------------------------------------------------ policies

    private VerticalLayout policiesTab() {
        Button add = new Button("Add policy", e -> openPolicy(new SlaPolicyEntity()));
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        policyGrid.setSizeFull();
        policyGrid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        policyGrid.addColumn(SlaPolicyEntity::getName).setHeader("Name").setAutoWidth(true);
        policyGrid.addColumn(p -> p.getStage() + (p.getVendor() == null ? "" : " / " + p.getVendor())).setHeader("Stage").setAutoWidth(true);
        policyGrid.addColumn(p -> p.isGlobal() ? "Global" : (p.getSiteName() == null ? "" : "Site " + p.getSiteName() + " ")
                + (p.getOrganization() == null ? "" : "Org " + p.getOrganization())).setHeader("Applies to").setAutoWidth(true);
        policyGrid.addColumn(p -> UiFormat.duration(java.time.Duration.ofMinutes(p.getTargetMinutes())) + (p.getClockMode() == ClockMode.BUSINESS ? " working" : ""))
                .setHeader("Target").setAutoWidth(true);
        policyGrid.addColumn(p -> p.getWarningPercent() + "%").setHeader("Warn at").setAutoWidth(true);
        policyGrid.addComponentColumn(p -> p.isEnabled() ? Badges.of("Enabled", Tone.SUCCESS) : Badges.of("Disabled", Tone.NEUTRAL)).setHeader("State");
        policyGrid.addComponentColumn(p -> {
            Button edit = new Button("Edit", e -> openPolicy(p));
            Button delete = new Button("Delete", e -> {
                try {
                    service.deletePolicy(p.getId());
                    reloadPolicies();
                } catch (AccessDeniedException ex) {
                    UiFormat.error(ex.getMessage() == null ? "You are not authorized to do that." : ex.getMessage());
                } catch (IllegalArgumentException ex) {
                    UiFormat.error(ex.getMessage());
                }
            });
            edit.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            delete.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY, ButtonVariant.LUMO_ERROR);
            return new HorizontalLayout(edit, delete);
        }).setHeader("").setAutoWidth(true);

        reloadPolicies();

        VerticalLayout layout = new VerticalLayout(add, policyGrid);
        layout.setSizeFull();
        layout.setPadding(false);
        layout.expand(policyGrid);
        return layout;
    }

    private void reloadPolicies() {
        policyGrid.setItems(service.findPolicies());
    }

    private void openPolicy(SlaPolicyEntity policy) {
        boolean isNew = policy.getId() == null;
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(isNew ? "Add SLA policy" : "Edit SLA policy");
        dialog.setWidth("680px");
        dialog.setMaxWidth("96vw");

        TextField name = new TextField("Name");
        name.setValue(policy.getName() == null ? "" : policy.getName());

        Select<SlaStage> stage = new Select<>();
        stage.setLabel("Stage");
        stage.setItems(SlaStage.values());
        stage.setItemLabelGenerator(s -> switch (s) {
            case UPCOMING -> "Waiting for images";
            case ACQUIRED -> "Acquired, waiting to start processing";
            case PROCESSING -> "In processing";
            case PROCESSED -> "Processed, waiting for completion";
            case TOTAL -> "Total turnaround (images received to completed)";
            case THIRD_PARTY -> "Third party (sent to result)";
        });
        stage.setValue(policy.getStage() == null ? SlaStage.PROCESSING : policy.getStage());

        Select<Vendor> vendor = new Select<>();
        vendor.setLabel("Vendor (third-party targets only)");
        vendor.setItems(Vendor.values());
        vendor.setEmptySelectionAllowed(true);
        vendor.setValue(policy.getVendor());

        TextField site = new TextField("Site (blank = every site)");
        site.setValue(policy.getSiteName() == null ? "" : policy.getSiteName());
        TextField org = new TextField("Organization (blank = every organization)");
        org.setValue(policy.getOrganization() == null ? "" : policy.getOrganization());

        IntegerField hours = new IntegerField("Target (hours)");
        hours.setValue(Math.max(0, policy.getTargetMinutes() / 60));
        IntegerField minutes = new IntegerField("and minutes");
        minutes.setValue(policy.getTargetMinutes() % 60);
        IntegerField warn = new IntegerField("Warn at (% of target)");
        warn.setValue(policy.getWarningPercent());

        Select<ClockMode> clock = new Select<>();
        clock.setLabel("Measured in");
        clock.setItems(ClockMode.values());
        clock.setItemLabelGenerator(c -> c == ClockMode.CALENDAR ? "Calendar time (24/7)" : "Working time (business calendar)");
        clock.setValue(policy.getClockMode());

        ComboBox<BusinessCalendarEntity> calendar = new ComboBox<>("Business calendar");
        List<BusinessCalendarEntity> calendars = service.findCalendars().stream().filter(BusinessCalendarEntity::isActive).toList();
        calendar.setItems(calendars);
        calendar.setItemLabelGenerator(BusinessCalendarEntity::getName);
        calendar.setClearButtonVisible(true);
        calendars.stream().filter(c -> c.getId().equals(policy.getCalendarId())).findFirst().ifPresent(calendar::setValue);

        Checkbox enabled = new Checkbox("Enabled");
        enabled.setValue(policy.isEnabled());

        FormLayout form = new FormLayout(name, stage, vendor, clock, site, org, hours, minutes, warn, calendar, enabled);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("520px", 2));

        Div hint = new Div(new Span(currentUser.isSystemAdmin()
                ? "As a system administrator you can manage global policies."
                : "Only a system administrator can create or change a policy that applies to every site and organization."));
        hint.getStyle().set("color", "var(--lumo-secondary-text-color)");

        Button save = new Button("Save", e -> {
            policy.setName(name.getValue());
            policy.setStage(stage.getValue());
            policy.setVendor(vendor.getValue());
            policy.setSiteName(site.getValue());
            policy.setOrganization(org.getValue());
            policy.setTargetMinutes((hours.getValue() == null ? 0 : hours.getValue()) * 60 + (minutes.getValue() == null ? 0 : minutes.getValue()));
            policy.setWarningPercent(warn.getValue() == null ? 0 : warn.getValue());
            policy.setClockMode(clock.getValue());
            policy.setCalendarId(calendar.getValue() == null ? null : calendar.getValue().getId());
            policy.setEnabled(enabled.getValue());

            try {
                service.savePolicy(policy);
                UiFormat.success("Policy saved.");
                dialog.close();
                reloadPolicies();
            } catch (IllegalArgumentException ex) {
                UiFormat.error(ex.getMessage());
            } catch (AccessDeniedException ex) {
                UiFormat.error(ex.getMessage() == null || ex.getMessage().equals("Access Denied")
                        ? "You are not authorized to do that." : ex.getMessage());
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(new VerticalLayout(form, hint));
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), save);
        dialog.open();
    }

    // ------------------------------------------------------------------ calendars

    private VerticalLayout calendarsTab() {
        Button add = new Button("Add calendar", e -> openCalendar(new BusinessCalendarEntity()));
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        add.setEnabled(currentUser.isSystemAdmin());

        calendarGrid.setSizeFull();
        calendarGrid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);
        calendarGrid.addColumn(BusinessCalendarEntity::getName).setHeader("Name").setAutoWidth(true);
        calendarGrid.addColumn(BusinessCalendarEntity::getTimeZone).setHeader("Time zone").setAutoWidth(true);
        calendarGrid.addColumn(BusinessCalendarEntity::getWorkDays).setHeader("Working days").setAutoWidth(true);
        calendarGrid.addColumn(c -> c.getDayStart() + " – " + c.getDayEnd()).setHeader("Hours").setAutoWidth(true);
        calendarGrid.addComponentColumn(c -> c.isActive() ? Badges.of("Active", Tone.SUCCESS) : Badges.of("Inactive", Tone.NEUTRAL)).setHeader("State");
        calendarGrid.addComponentColumn(c -> {
            Button edit = new Button(currentUser.isSystemAdmin() ? "Edit" : "View", e -> openCalendar(c));
            edit.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            return edit;
        }).setHeader("").setAutoWidth(true);

        reloadCalendars();

        VerticalLayout layout = new VerticalLayout(add, calendarGrid);
        layout.setSizeFull();
        layout.setPadding(false);
        layout.expand(calendarGrid);
        return layout;
    }

    private void reloadCalendars() {
        calendarGrid.setItems(service.findCalendars());
    }

    private void openCalendar(BusinessCalendarEntity calendar) {
        boolean editable = currentUser.isSystemAdmin();
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(calendar.getId() == null ? "Add business calendar" : "Business calendar");
        dialog.setWidth("640px");
        dialog.setMaxWidth("96vw");

        TextField name = new TextField("Name");
        name.setValue(calendar.getName() == null ? "" : calendar.getName());
        TextField zone = new TextField("Time zone (IANA)");
        zone.setValue(calendar.getTimeZone());
        TextField days = new TextField("Working days");
        days.setHelperText("MON,TUE,WED,THU,FRI");
        days.setValue(calendar.getWorkDays());
        TimePicker start = new TimePicker("Day starts");
        start.setValue(calendar.getDayStart());
        TimePicker end = new TimePicker("Day ends");
        end.setValue(calendar.getDayEnd());
        Checkbox active = new Checkbox("Active");
        active.setValue(calendar.isActive());

        FormLayout form = new FormLayout(name, zone, days, active, start, end);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("480px", 2));

        VerticalLayout content = new VerticalLayout(form);
        content.setPadding(false);

        if (calendar.getId() != null) {
            content.add(holidays(calendar, editable));
        }

        name.setEnabled(editable);
        zone.setEnabled(editable);
        days.setEnabled(editable);
        start.setEnabled(editable);
        end.setEnabled(editable);
        active.setEnabled(editable);

        Button save = new Button("Save", e -> {
            calendar.setName(name.getValue());
            calendar.setTimeZone(zone.getValue().trim());
            calendar.setWorkDays(days.getValue());
            calendar.setDayStart(start.getValue() == null ? LocalTime.of(8, 0) : start.getValue());
            calendar.setDayEnd(end.getValue() == null ? LocalTime.of(17, 0) : end.getValue());
            calendar.setActive(active.getValue());

            try {
                service.saveCalendar(calendar);
                UiFormat.success("Calendar saved.");
                dialog.close();
                reloadCalendars();
            } catch (IllegalArgumentException ex) {
                UiFormat.error(ex.getMessage());
            } catch (AccessDeniedException ex) {
                UiFormat.error("You are not authorized to do that.");
            }
        });
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        save.setVisible(editable);

        dialog.add(content);
        dialog.getFooter().add(new Button("Close", e -> dialog.close()), save);
        dialog.open();
    }

    private VerticalLayout holidays(BusinessCalendarEntity calendar, boolean editable) {
        Grid<BusinessCalendarHolidayEntity> grid = new Grid<>(BusinessCalendarHolidayEntity.class, false);
        grid.addThemeVariants(GridVariant.LUMO_COMPACT);
        grid.addColumn(h -> h.getHolidayDate().toString()).setHeader("Holiday").setAutoWidth(true);
        grid.addColumn(h -> UiFormat.orDash(h.getName())).setHeader("Name").setFlexGrow(1);

        Runnable reload = () -> grid.setItems(service.holidaysOf(calendar.getId()));

        if (editable) {
            grid.addComponentColumn(h -> {
                Button remove = new Button("Remove", e -> {
                    service.removeHoliday(h.getId());
                    grid.setItems(service.holidaysOf(calendar.getId()));
                });
                remove.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY, ButtonVariant.LUMO_ERROR);
                return remove;
            });
        }

        reload.run();
        grid.setHeight("180px");

        DatePicker date = new DatePicker("Add holiday");
        TextField label = new TextField("Name");
        Button add = new Button("Add", e -> {
            try {
                service.addHoliday(calendar.getId(), date.getValue(), label.getValue());
                date.clear();
                label.clear();
                reload.run();
            } catch (IllegalArgumentException ex) {
                UiFormat.error(ex.getMessage());
            } catch (AccessDeniedException ex) {
                UiFormat.error("You are not authorized to do that.");
            }
        });
        HorizontalLayout addRow = new HorizontalLayout(date, label, add);
        addRow.setAlignItems(com.vaadin.flow.component.orderedlayout.FlexComponent.Alignment.END);
        addRow.setVisible(editable);

        VerticalLayout layout = new VerticalLayout(grid, addRow);
        layout.setPadding(false);
        return layout;
    }
}
