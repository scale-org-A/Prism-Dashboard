package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.service.notification.automation.AutomationValidationException;
import com.bms.processing.service.notification.legacy.LegacyEmailService;
import com.bms.processing.service.notification.legacy.LegacyEmailService.Row;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.confirmdialog.ConfirmDialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import org.springframework.security.access.AccessDeniedException;

/**
 * 10202026 The earlier email setup, now seen from Alerts > Delivery instead of a page of its own: the four event emails that were set up before
 * automation rules (patient created, processed, completed, error). They keep sending exactly as before. Here an administrator sees how many
 * people each one reaches, whether an automation rule now emails the same event, and can turn an event into an automation rule (made switched
 * off, to be read and switched on) or stop its earlier emails. Addresses are not shown anywhere.
 */
public class EarlierEmailPanel extends Div {

    private final LegacyEmailService service;
    private final Runnable changed;
    private final Grid<Row> grid = new Grid<>(Row.class, false);

    public EarlierEmailPanel(LegacyEmailService service, Runnable changed) {
        this.service = service;
        this.changed = changed;

        setId("nc-earlier-setup");

        Span intro = new Span("These emails were set up before automation rules existed and keep working exactly as before. "
                + "When an automation rule emails the same person about the same event, that person gets the rule's email and not the earlier one, "
                + "so nobody receives two. Convert an event to an automation rule to manage it here.");
        intro.addClassName("nc-muted");

        grid.setId("nc-earlier-grid");
        grid.addClassName("nc-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_NO_BORDER, GridVariant.LUMO_COMPACT);
        grid.setAllRowsVisible(true);
        grid.addColumn(r -> r.event().label()).setHeader("Event").setAutoWidth(true);
        grid.addColumn(r -> r.enabledRecipients() + " of " + r.recipients()).setHeader("People it reaches").setAutoWidth(true);
        grid.addColumn(r -> r.ownTemplate() ? "Its own wording" : "Standard wording").setHeader("Wording").setAutoWidth(true);
        grid.addComponentColumn(this::stateCell).setHeader("State").setAutoWidth(true);
        grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFlexGrow(0);

        add(new H3("Earlier email setup"), intro, grid);
        reload();
    }

    public final void reload() {
        grid.setItems(service.list());
    }

    private Div stateCell(Row r) {
        Div cell = new Div();

        if (!r.sending()) {
            cell.add(Badges.of("Off", Tone.NEUTRAL, "Nobody is set up to receive it."));
        } else {
            cell.add(Badges.of("Sending", Tone.SUCCESS));
        }

        if (r.rulesOn() > 0) {
            cell.add(new Span(" "), Badges.of(r.rulesOn() + " rule" + (r.rulesOn() == 1 ? "" : "s") + " on", Tone.INFO,
                    "An automation rule that emails this event is on: the people it names get its email instead of this one."));
        }

        if (r.converted()) {
            cell.add(new Span(" "), Badges.of("Converted", Tone.INFO, "An automation rule was made from this event."));
        }

        return cell;
    }

    private HorizontalLayout actions(Row r) {
        Button convert = new Button("Make a rule", e -> convert(r));
        convert.addThemeVariants(ButtonVariant.LUMO_SMALL);
        convert.addClassName("earlier-convert");
        convert.setEnabled(r.event().trigger() != null && r.sending() && !r.converted());

        if (r.event().trigger() == null) {
            convert.getElement().setAttribute("title", "There is no automation trigger for this event yet.");
        }

        Button off = new Button("Stop these emails", e -> confirmOff(r));
        off.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_ERROR, ButtonVariant.LUMO_TERTIARY);
        off.addClassName("earlier-off");
        off.setEnabled(r.sending());

        HorizontalLayout row = new HorizontalLayout(convert, off);
        row.setSpacing(false);

        return row;
    }

    private void convert(Row r) {
        try {
            service.convertToRule(r.event().key());
            UiFormat.success("A rule was made for \"" + r.event().label() + "\". It is switched off: open it under Automation Rules, read it and switch it on.");
            changed.run();
            reload();
        } catch (AutomationValidationException ex) {
            UiFormat.error(ex.getMessage());
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not allowed to do that.");
        }
    }

    private void confirmOff(Row r) {
        ConfirmDialog confirm = new ConfirmDialog();
        confirm.setHeader("Stop the \"" + r.event().label() + "\" emails?");
        confirm.setText("The " + r.enabledRecipients() + " people on this list will no longer be emailed about this event by the earlier setup. "
                + "Their addresses stay on file. To tell them again, make an automation rule.");
        confirm.setCancelable(true);
        confirm.setConfirmText("Stop these emails");
        confirm.setConfirmButtonTheme("error primary");
        confirm.addConfirmListener(e -> {
            try {
                service.switchOff(r.event().key());
                UiFormat.success("The earlier emails for this event were stopped.");
                changed.run();
                reload();
            } catch (AccessDeniedException ex) {
                UiFormat.error("You are not allowed to do that.");
            }
        });
        confirm.open();
    }
}
