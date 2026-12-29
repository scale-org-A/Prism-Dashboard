package com.bms.processing.views.manage;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.PageHeader;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.IntakeRelayArrivalEntity;
import com.bms.processing.layouts.MainLayout;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.intake.IntakeRelayAdminService;
import com.bms.processing.service.intake.IntakeRelayAdminService.InvalidSettingsException;
import com.bms.processing.service.intake.IntakeRelayAdminService.Settings;
import com.bms.processing.service.intake.IntakeRelayAdminService.Status;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.RolesAllowed;
import org.springframework.security.access.AccessDeniedException;

import java.time.Clock;

/**
 * 10202026 Intake Relay (Administration, system administrators): the BMS_CACHE study-arrival relay at a glance. Whether it is on and healthy, how
 * many reports and studies it has handled, the studies waiting to settle or whose lookup failed, the settings (on or off, the archive endpoint the
 * one-study lookup uses, the settling window, the number of lookup attempts) and the studies it has seen with a link to each one's intake
 * candidate in Upcoming. No patient detail appears here: studies are shown by a short form of their UID.
 */
@PageTitle("Intake Relay")
@RolesAllowed("SYSTEM_ADMIN")
@Route(value = "manage/intake-relay", layout = MainLayout.class)
public class IntakeRelayView extends VerticalLayout {

    private final IntakeRelayAdminService service;
    private final Clock clock;

    private final Div health = new Div();
    private final Div cards = new Div();
    private final Div facts = new Div();
    private final ComboBox<DicomDiscoveryEndpointEntity> endpoint = new ComboBox<>("Archive endpoint for the study lookup");
    private final IntegerField settle = new IntegerField("Settling window (seconds)");
    private final IntegerField attempts = new IntegerField("Lookup attempts before giving up");
    private final Button toggle = new Button();
    private final Button save = new Button("Save settings");
    private final Grid<IntakeRelayArrivalEntity> grid = new Grid<>(IntakeRelayArrivalEntity.class, false);

    private Status current;

    public IntakeRelayView(IntakeRelayAdminService service, Clock clock) {
        this.service = service;
        this.clock = clock;

        addClassName("prism-page");
        setPadding(false);
        setSpacing(true);
        setSizeFull();

        add(PageHeader.of("Intake Relay").help("Every new study BMS_CACHE reports becomes an intake candidate in Upcoming and tells the Prism team. "
                + "It never retrieves, moves or changes anything in the archive and never creates a patient record by itself."));

        health.setId("relay-health");
        cards.setId("relay-cards");
        cards.addClassName("nc-stats");
        facts.setId("relay-facts");
        facts.addClassName("nc-muted");

        configureSettings();
        configureGrid();

        Div settings = new Div(new H3("Settings"), endpoint, settle, attempts, new HorizontalLayout(toggle, save));
        settings.addClassName("nc-card");
        settings.setId("relay-settings");

        Div arrivals = new Div(new H3("Studies reported"), grid);
        arrivals.addClassName("nc-card");
        arrivals.setWidthFull();

        add(health, cards, facts, settings, arrivals);
        refresh();
    }

    // ------------------------------------------------------------------ build

    private void configureSettings() {
        endpoint.setId("relay-endpoint");
        endpoint.setItems(service.lookupEndpoints());
        endpoint.setItemLabelGenerator(DicomDiscoveryEndpointEntity::getName);
        endpoint.setWidth("28rem");
        endpoint.setHelperText("The archive's DICOMweb address, used to look up one study after it settled. Studies are never listed or polled.");

        settle.setId("relay-settle");
        settle.setMin(10);
        settle.setMax(3600);
        settle.setStepButtonsVisible(true);
        settle.setHelperText("How long without a new report before a study is looked at. It is not a promise that all images arrived.");

        attempts.setId("relay-attempts");
        attempts.setMin(1);
        attempts.setMax(50);
        attempts.setStepButtonsVisible(true);

        toggle.setId("relay-toggle");
        toggle.addClickListener(e -> confirmToggle());

        save.setId("relay-save");
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        save.addClickListener(e -> apply(current.enabled()));
    }

    private void configureGrid() {
        grid.setId("relay-grid");
        grid.addClassName("nc-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_COMPACT, GridVariant.LUMO_NO_BORDER);
        grid.setAllRowsVisible(true);
        grid.addColumn(a -> shortUid(a.getStudyInstanceUid())).setHeader("Study").setAutoWidth(true);
        grid.addColumn(a -> a.getSourceAe() == null ? "—" : a.getSourceAe()).setHeader("Source AE").setAutoWidth(true);
        grid.addComponentColumn(a -> a.getState() == IntakeRelayArrivalEntity.State.ARRIVING ? Badges.of("Arriving", Tone.INFO) : Badges.of("Settled", Tone.SUCCESS))
                .setHeader("State").setAutoWidth(true);
        grid.addColumn(a -> a.getSeriesCount() + " series, " + a.getInstanceCount() + " images reported").setHeader("Reported").setAutoWidth(true);
        grid.addColumn(a -> UiFormat.ago(a.getLastEventAt(), clock.instant())).setHeader("Last report").setAutoWidth(true);
        grid.addComponentColumn(this::lookupCell).setHeader("Lookup").setAutoWidth(true);
        grid.addComponentColumn(this::actions).setHeader("").setAutoWidth(true).setFlexGrow(0);
    }

    private Div lookupCell(IntakeRelayArrivalEntity a) {
        Div cell = new Div();

        switch (a.getLookupState()) {
            case DONE -> cell.add(Badges.of("Done", Tone.SUCCESS));
            case FAILED -> cell.add(Badges.of("Failed", Tone.ERROR, a.getLastErrorType() == null ? "Gave up" : a.getLastErrorType()));
            case PENDING -> cell.add(Badges.of(a.getLookupAttempts() == 0 ? "Waiting" : "Retrying (" + a.getLookupAttempts() + ")", Tone.WARNING,
                    a.getLastErrorType() == null ? "Not looked up yet" : a.getLastErrorType()));
        }

        return cell;
    }

    private HorizontalLayout actions(IntakeRelayArrivalEntity a) {
        HorizontalLayout row = new HorizontalLayout();
        row.setSpacing(false);

        if (a.getDiscoveredStudyId() != null) {
            Button open = new Button("Open", e -> UI.getCurrent().navigate("upcoming", com.vaadin.flow.router.QueryParameters.simple(
                    java.util.Map.of("study", String.valueOf(a.getDiscoveredStudyId())))));
            open.addThemeVariants(ButtonVariant.LUMO_SMALL);
            open.addClassName("relay-open");
            row.add(open);
        }

        if (a.getLookupState() != IntakeRelayArrivalEntity.Lookup.DONE) {
            Button retry = new Button("Retry lookup", e -> guarded(() -> {
                service.retryLookup(a.getId());
                UiFormat.success("The lookup will run again within a few seconds.");
                refresh();
            }));
            retry.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            retry.addClassName("relay-retry");
            row.add(retry);
        }

        return row;
    }

    // ------------------------------------------------------------------ data

    private void refresh() {
        try {
            current = service.status();
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not allowed to see this.");

            return;
        }

        health.removeAll();
        Span badge = switch (current.health()) {
            case HEALTHY -> Badges.of("Healthy", Tone.SUCCESS);
            case DEGRADED -> Badges.of("Degraded", Tone.WARNING);
            case DOWN -> Badges.of("Down", Tone.ERROR);
            case UNKNOWN -> Badges.of(current.enabled() ? "Unknown" : "Off", Tone.NEUTRAL);
        };
        badge.setId("relay-health-badge");
        Span message = new Span(" " + current.healthMessage());
        message.setId("relay-health-message");
        health.add(badge, message);
        health.getElement().setAttribute("data-health", current.health().name());
        health.getElement().setAttribute("data-enabled", String.valueOf(current.enabled()));

        cards.removeAll();
        cards.add(card("Reports (24 h)", String.valueOf(current.eventsLast24Hours()), "relay-card-events"),
                card("Waiting to settle", String.valueOf(current.arriving()), "relay-card-arriving"),
                card("Settled studies", String.valueOf(current.settled()), "relay-card-settled"),
                card("Lookups retrying", String.valueOf(current.lookupsPending()), "relay-card-pending"),
                card("Lookups failed", String.valueOf(current.lookupsFailed()), "relay-card-failed"));

        facts.setText("Last report " + (current.lastEventAt() == null ? "never" : UiFormat.ago(current.lastEventAt(), clock.instant()))
                + " · switched on first " + (current.activatedAt() == null ? "never (reports from before that are history)" : UiFormat.dateTime(current.activatedAt()))
                + " · credential " + (current.credentialConfigured() ? "configured on the server" : "NOT configured on the server")
                + (current.endpointPollerOn() ? " · the study poller is also on for this endpoint (separate from the relay)" : "")
                + (current.historicalLast24Hours() > 0 ? " · " + current.historicalLast24Hours() + " report(s) from before activation ignored" : ""));

        endpoint.setValue(service.lookupEndpoints().stream().filter(e -> e.getId().equals(current.endpointId())).findFirst().orElse(null));
        settle.setValue(current.settleSeconds());
        attempts.setValue(current.maxLookupAttempts());
        toggle.setText(current.enabled() ? "Switch the relay off" : "Switch the relay on");
        toggle.removeThemeVariants(ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_PRIMARY);
        toggle.addThemeVariants(current.enabled() ? ButtonVariant.LUMO_ERROR : ButtonVariant.LUMO_PRIMARY);

        grid.setItems(service.recent());
    }

    private void confirmToggle() {
        ConfirmDialog confirm = new ConfirmDialog();
        boolean turnOn = !current.enabled();

        confirm.setHeader(turnOn ? "Switch the relay on?" : "Switch the relay off?");
        confirm.setText(turnOn
                ? "From now on, studies BMS_CACHE reports are collected and become intake candidates. Reports from before this moment are history and are ignored."
                : "Reports from the agent are refused with \"try again later\" until it is switched on again; a well-behaved agent keeps them and delivers them afterwards.");
        confirm.setCancelable(true);
        confirm.setConfirmText(turnOn ? "Switch on" : "Switch off");
        confirm.addConfirmListener(e -> apply(turnOn));
        confirm.open();
    }

    private void apply(boolean enabled) {
        guarded(() -> {
            service.update(new Settings(enabled, endpoint.getValue() == null ? null : endpoint.getValue().getId(),
                    settle.getValue() == null ? 0 : settle.getValue(), attempts.getValue() == null ? 0 : attempts.getValue()));
            UiFormat.success(enabled == current.enabled() ? "Settings saved." : enabled ? "The relay is on." : "The relay is off.");
            refresh();
        });
    }

    private void guarded(Runnable action) {
        try {
            action.run();
        } catch (InvalidSettingsException ex) {
            UiFormat.error(ex.getMessage());
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not allowed to do that.");
        }
    }

    private static Div card(String label, String value, String id) {
        Span v = new Span(value);
        v.addClassName("nc-stat__value");
        Span l = new Span(label);
        l.addClassName("nc-stat__label");

        Div box = new Div(v, new Div(l));
        box.addClassName("nc-stat");
        box.setId(id);

        return box;
    }

    /** A UID is an identifier, not a patient detail, but it is long: its last 14 characters tell studies apart. */
    static String shortUid(String uid) {
        return uid == null ? "" : uid.length() <= 18 ? uid : "…" + uid.substring(uid.length() - 14);
    }

    HealthStatus healthForTests() {
        return current.health();
    }
}
