package com.bms.processing.views.manage;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.HealthCheckResultEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.health.HealthAggregator.Level;
import com.bms.processing.service.health.HealthAggregator.Node;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
import com.bms.processing.service.health.HealthMonitorService.Round;
import com.bms.processing.service.health.SystemHealthService;
import com.bms.processing.service.health.SystemHealthService.Overview;
import com.bms.processing.service.health.SystemHealthService.Update;
import com.vaadin.flow.component.AttachEvent;
import com.vaadin.flow.component.DetachEvent;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.formlayout.FormLayout;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.treegrid.TreeGrid;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.shared.Registration;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;

/**
 * System health for system administrators: how each component, system, site and the organization is doing, and what is
 * not known. Unknown is shown as unknown, never as healthy, and a component nobody monitors is labelled "Not monitored".
 * The route admits SYSTEM_ADMIN only and {@link SystemHealthService} checks every call again.
 */
@PageTitle("System Health")
@RolesAllowed("SYSTEM_ADMIN")
@Route(value = "manage/health", layout = MainLayout.class)
public class SystemHealthView extends VerticalLayout {

    private final SystemHealthService service;
    private final TreeGrid<Node> grid = new TreeGrid<>();
    private final Div summary = new Div();
    private Registration pollRegistration;

    public SystemHealthView(SystemHealthService service) {
        this.service = service;

        setSizeFull();
        setPadding(true);


        Button all = new Button("Check all now", e -> guarded(() -> {
            Round round = service.recheckAll();
            UiFormat.success(round.checked() + " checked, " + round.problems() + " with problems.");
            reload();
        }));
        all.setId("health-check-all");
        all.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        Button refresh = new Button("Refresh", e -> reload());
        refresh.setId("health-refresh");

        HorizontalLayout bar = new HorizontalLayout(all, refresh);
        bar.setDefaultVerticalComponentAlignment(FlexComponent.Alignment.CENTER);

        summary.setId("health-summary");
        summary.getStyle().set("display", "flex").set("gap", "0.5rem").set("align-items", "center").set("flex-wrap", "wrap");

        configureGrid();
        add(com.bms.processing.components.ui.PageHeader.of("System Health")
                .help("Checks run in the background. A result older than three check intervals is shown as unknown, and a component "
                        + "nobody monitors is not counted. Components that contact another system (identity provider, archives, DICOM peers, mail "
                        + "server) start switched off: turn them on under Details."), bar, summary, grid);
        expand(grid);
        reload();
    }

    @Override
    protected void onAttach(AttachEvent event) {
        // the page keeps itself current: the notification bell already polls once a minute, this listens to the same tick
        pollRegistration = event.getUI().addPollListener(poll -> reload());
    }

    @Override
    protected void onDetach(DetachEvent event) {
        if (pollRegistration != null) {
            pollRegistration.remove();
            pollRegistration = null;
        }
    }

    private void configureGrid() {
        grid.setId("health-grid");
        grid.setSizeFull();
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT);

        grid.addComponentHierarchyColumn(node -> {
            Span name = new Span(node.name());
            name.getStyle().set("font-weight", node.level() == Level.COMPONENT ? "400" : "600");

            return name;
        }).setHeader("Component").setAutoWidth(true).setFlexGrow(2);

        grid.addComponentColumn(this::statusCell).setHeader("Status").setAutoWidth(true);
        grid.addColumn(this::detail).setHeader("Detail").setAutoWidth(true).setFlexGrow(3);
        grid.addColumn(node -> node.entry() == null ? "" : UiFormat.ago(node.entry().state().checkedAt(), Instant.now())).setHeader("Last checked").setAutoWidth(true);
        grid.addColumn(node -> node.entry() == null || node.entry().component().getLastLatencyMs() == null ? ""
                : node.entry().component().getLastLatencyMs() + " ms").setHeader("Took").setAutoWidth(true);
        grid.addColumn(node -> node.entry() == null ? "" : node.entry().component().getCriticality().name().toLowerCase()).setHeader("Criticality").setAutoWidth(true);
        grid.addComponentColumn(node -> {
            if (node.entry() == null) {
                return new Span();
            }

            Button details = new Button("Details", e -> openDetails(node.entry().component()));
            details.addThemeVariants(ButtonVariant.LUMO_SMALL);
            details.addClassName("health-details");
            details.getElement().setAttribute("data-key", node.entry().component().getComponentKey());

            return details;
        }).setHeader("").setAutoWidth(true).setFlexGrow(0);
    }

    private Span statusCell(Node node) {
        if (node.entry() != null && !node.entry().state().monitored()) {
            return Badges.of("Not monitored", Tone.NEUTRAL, "Nobody checks this component. Turn monitoring on under Details.");
        }

        Span badge = badge(node.status());

        if (node.level() != Level.COMPONENT) {
            Span wrapper = new Span(badge, new Span(" " + node.monitored() + " of " + node.total() + " monitored"));
            wrapper.getChildren().skip(1).forEach(c -> c.getElement().getStyle().set("font-size", "var(--lumo-font-size-xs)")
                    .set("color", "var(--lumo-secondary-text-color)"));

            return wrapper;
        }

        return badge;
    }

    private String detail(Node node) {
        if (node.entry() != null) {
            return UiFormat.orDash(node.entry().state().reason());
        }

        if (node.status() == HealthStatus.UNKNOWN && node.monitored() == 0) {
            return "Nothing below is monitored, so nothing is known.";
        }

        return "";
    }

    static Span badge(HealthStatus status) {
        return switch (status) {
            case HEALTHY -> Badges.of(status.label(), Tone.SUCCESS);
            case DEGRADED -> Badges.of(status.label(), Tone.WARNING);
            case DOWN -> Badges.of(status.label(), Tone.ERROR);
            case UNKNOWN -> Badges.of(status.label(), Tone.NEUTRAL, "Not enough recent information to say.");
        };
    }

    // ------------------------------------------------------------------ data

    private void reload() {
        try {
            Overview overview = service.overview();

            summary.removeAll();

            for (HealthStatus status : HealthStatus.values()) {
                Span count = badge(status);
                count.setText(status.label() + " " + overview.counts().get(status));
                count.addClassName("health-count-" + status.name().toLowerCase());
                summary.add(count);
            }

            summary.add(Badges.of("Not monitored " + overview.unmonitored(), Tone.NEUTRAL));

            Span asOf = new Span("as of " + UiFormat.dateTime(overview.generatedAt()));
            asOf.getStyle().set("color", "var(--lumo-secondary-text-color)");
            summary.add(asOf);

            List<Node> roots = List.of(overview.root());
            grid.setItems(roots, Node::children);
            grid.expandRecursively(roots, 3);
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not allowed to see system health.");
        }
    }

    // ------------------------------------------------------------------ one component

    private void openDetails(HealthComponentEntity component) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(component.getDisplayName());
        dialog.setWidth("820px");
        dialog.setMaxWidth("96vw");

        Checkbox enabled = new Checkbox("Monitor this component", component.isEnabled());
        enabled.setId("health-enabled");

        Select<HealthCriticality> criticality = new Select<>();
        criticality.setLabel("Criticality");
        criticality.setItems(HealthCriticality.values());
        criticality.setItemLabelGenerator(c -> switch (c) {
            case CRITICAL -> "Critical: its failure takes its system down";
            case IMPORTANT -> "Important: its failure degrades its system";
            case OPTIONAL -> "Optional: never worse than degraded";
        });
        criticality.setValue(component.getCriticality());

        IntegerField interval = new IntegerField("Check every (seconds)");
        interval.setValue(component.getIntervalSeconds());
        interval.setMin(15);
        interval.setMax(86_400);

        IntegerField notify = new IntegerField("Tell people after this many failed checks in a row");
        notify.setValue(component.getNotifyAfterFailures());
        notify.setMin(1);
        notify.setMax(20);

        TextField system = new TextField("System");
        system.setValue(component.getSystemName());

        TextField site = new TextField("Site (empty: organization-wide)");
        site.setValue(component.getSiteName() == null ? "" : component.getSiteName());

        FormLayout form = new FormLayout(enabled, criticality, interval, notify, system, site);
        form.setResponsiveSteps(new FormLayout.ResponsiveStep("0", 1), new FormLayout.ResponsiveStep("600px", 2));

        Grid<HealthCheckResultEntity> history = new Grid<>(HealthCheckResultEntity.class, false);
        history.setId("health-history");
        history.addThemeVariants(GridVariant.LUMO_COMPACT, GridVariant.LUMO_ROW_STRIPES);
        history.setHeight("240px");
        history.addColumn(r -> UiFormat.dateTime(r.getCheckedAt())).setHeader("When").setAutoWidth(true);
        history.addComponentColumn(r -> badge(r.getStatus())).setHeader("Status").setAutoWidth(true);
        history.addColumn(r -> r.getLatencyMs() == null ? "" : r.getLatencyMs() + " ms").setHeader("Took").setAutoWidth(true);
        history.addColumn(r -> UiFormat.orDash(r.getMessage())).setHeader("Message").setAutoWidth(true).setFlexGrow(3);
        history.setItems(service.history(component.getId(), 50));

        Button save = new Button("Save", e -> guarded(() -> {
            service.update(component.getId(), new Update(enabled.getValue(), criticality.getValue(),
                    interval.getValue() == null ? 0 : interval.getValue(), system.getValue(), site.getValue(),
                    notify.getValue() == null ? 0 : notify.getValue()));
            dialog.close();
            UiFormat.success("Saved.");
            reload();
        }));
        save.setId("health-save");
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        Button check = new Button("Check now", e -> guarded(() -> {
            Measured m = service.recheck(component.getId());
            UiFormat.success("Checked: " + m.status().label() + ".");
            history.setItems(service.history(component.getId(), 50));
            reload();
        }));
        check.setId("health-check-now");

        Span heading = new Span("Recent checks");
        heading.getStyle().set("font-weight", "600");

        dialog.add(new VerticalLayout(form, heading, history));
        dialog.getFooter().add(check, new Button("Close", e -> dialog.close()), save);
        dialog.open();
    }

    private void guarded(Runnable action) {
        try {
            action.run();
        } catch (IllegalArgumentException ex) {
            UiFormat.error(ex.getMessage());
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not allowed to do that.");
        }
    }
}
