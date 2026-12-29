package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.EmailDeliveryAttemptEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.service.notification.NotificationAdminService;
import com.bms.processing.service.notification.automation.NotificationRuleService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.icon.VaadinIcon;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.select.Select;

import java.util.List;
import java.util.Map;

/**
 * Where emails are followed after a rule or the application queued them: how many are waiting, sent, failed or cancelled, the list for
 * the chosen status with the rule that queued each, every attempt made to send it, and the two actions an administrator has, retry a
 * failed email and cancel one that should not be sent. Addresses and message text are not shown here.
 */
public class DeliveryPanel extends Div {

    private final NotificationAdminService admin;
    private final NotificationRuleService rules;
    private final java.time.Clock clock;
    private final Runnable changed;

    private final Select<EmailOutboxStatus> status = new Select<>();
    private final Grid<EmailOutboxEntity> grid = new Grid<>(EmailOutboxEntity.class, false);
    private final Div counts = new Div();
    private final Div empty = new Div();

    public DeliveryPanel(NotificationAdminService admin, NotificationRuleService rules, java.time.Clock clock, Runnable changed) {
        this(admin, rules, clock, changed, List.of());
    }

    /** {@code below} are sections shown under the email queue (the earlier setup and the built-in routing, 10202026). */
    public DeliveryPanel(NotificationAdminService admin, NotificationRuleService rules, java.time.Clock clock, Runnable changed,
                         List<com.vaadin.flow.component.Component> below) {
        this.admin = admin;
        this.rules = rules;
        this.clock = clock;
        this.changed = changed;

        addClassName("nc-card");

        counts.addClassName("nc-note");
        counts.setId("nc-delivery-counts");

        status.setLabel("Show emails that are");
        status.setItems(EmailOutboxStatus.FAILED, EmailOutboxStatus.PENDING, EmailOutboxStatus.SENT, EmailOutboxStatus.DISCARDED);
        status.setItemLabelGenerator(s -> switch (s) {
            case FAILED -> "Failed";
            case PENDING -> "Waiting";
            case SENT -> "Sent";
            case DISCARDED -> "Cancelled";
            default -> s.name();
        });
        status.setValue(EmailOutboxStatus.FAILED);
        status.setId("nc-delivery-status");
        status.addValueChangeListener(e -> reload());

        grid.setId("nc-delivery-grid");
        grid.addClassName("nc-grid");
        grid.addThemeVariants(GridVariant.LUMO_ROW_STRIPES, GridVariant.LUMO_NO_BORDER);
        grid.setAllRowsVisible(true);
        grid.addColumn(e -> UiFormat.dateTime(e.getCreatedAt())).setHeader("Queued").setAutoWidth(true);
        grid.addColumn(EmailOutboxEntity::getSubject).setHeader("Subject").setFlexGrow(3).setAutoWidth(true);
        grid.addColumn(e -> ruleName(e.getRuleId())).setHeader("Queued by").setAutoWidth(true);
        grid.addColumn(EmailOutboxEntity::getAttempts).setHeader("Attempts").setAutoWidth(true);
        grid.addColumn(e -> e.getLastErrorType() == null ? "" : e.getLastErrorType()).setHeader("Last problem").setAutoWidth(true);
        grid.addColumn(e -> e.getStatus() == EmailOutboxStatus.PENDING ? "Next try " + UiFormat.dateTime(e.getNextAttemptAt()) : "").setHeader("Next").setAutoWidth(true);
        grid.addComponentColumn(this::actions).setHeader("Actions").setAutoWidth(true).setFlexGrow(0);

        empty.addClassName("nc-empty");
        empty.setId("nc-delivery-empty");

        Button refresh = new Button("Refresh", VaadinIcon.REFRESH.create(), e -> reload());
        Div toolbar = new Div(status, refresh);
        toolbar.addClassName("nc-toolbar");

        add(counts, toolbar, grid, empty);
        below.forEach(this::add);
        reload();
    }

    public final void reload() {
        Map<EmailOutboxStatus, Long> c = admin.outboxCounts();
        counts.setText("Waiting " + c.getOrDefault(EmailOutboxStatus.PENDING, 0L) + " · Sent " + c.getOrDefault(EmailOutboxStatus.SENT, 0L)
                + " · Failed " + c.getOrDefault(EmailOutboxStatus.FAILED, 0L) + " · Cancelled " + c.getOrDefault(EmailOutboxStatus.DISCARDED, 0L)
                + ". A failed email is retried automatically with growing delays before it is given up.");

        List<EmailOutboxEntity> rows = admin.outbox(status.getValue(), 200);

        grid.setItems(rows);
        grid.setVisible(!rows.isEmpty());
        empty.setVisible(rows.isEmpty());
        empty.removeAll();
        empty.add(new Div(new Span(rows.isEmpty() ? "Nothing here" : "")), new Span("No emails with this status."));
    }

    private String ruleName(Long ruleId) {
        if (ruleId == null) {
            return "The application";
        }

        return rules.get(ruleId).map(r -> r.rule().getName()).orElse("A rule that was deleted");
    }

    private HorizontalLayout actions(EmailOutboxEntity e) {
        HorizontalLayout row = new HorizontalLayout();
        row.setSpacing(false);

        row.add(TemplatesPanel.icon(VaadinIcon.LIST, "Attempts for this email", () -> attempts(e)));

        if (e.getStatus() == EmailOutboxStatus.FAILED) {
            row.add(TemplatesPanel.icon(VaadinIcon.REFRESH, "Retry this email", () -> {
                admin.retry(e.getId());
                UiFormat.success("Queued for another try.");
                changed.run();
                reload();
            }));
        }

        if (e.getStatus() == EmailOutboxStatus.FAILED || e.getStatus() == EmailOutboxStatus.PENDING) {
            row.add(TemplatesPanel.icon(VaadinIcon.CLOSE_CIRCLE_O, "Cancel this email", () -> {
                admin.discard(e.getId());
                UiFormat.success("Email cancelled.");
                changed.run();
                reload();
            }));
        }

        return row;
    }

    private void attempts(EmailOutboxEntity e) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Attempts to send \"" + e.getSubject() + "\"");
        dialog.setWidth("40rem");
        dialog.setMaxWidth("96vw");

        Grid<EmailDeliveryAttemptEntity> g = new Grid<>(EmailDeliveryAttemptEntity.class, false);
        g.setId("nc-attempt-grid");
        g.addClassName("nc-grid");
        g.addColumn(EmailDeliveryAttemptEntity::getAttemptNo).setHeader("Attempt").setAutoWidth(true);
        g.addColumn(a -> UiFormat.dateTime(a.getAttemptedAt())).setHeader("When").setAutoWidth(true);
        g.addComponentColumn(a -> EmailDeliveryAttemptEntity.SENT.equals(a.getOutcome()) ? Badges.of("Sent", Tone.SUCCESS) : Badges.of("Failed", Tone.ERROR))
                .setHeader("Result").setAutoWidth(true);
        g.addColumn(a -> a.getErrorType() == null ? "" : a.getErrorType()).setHeader("Problem").setAutoWidth(true);
        g.setItems(admin.attemptsOf(e.getId()));

        dialog.add(g);
        dialog.getFooter().add(new Button("Close", b -> dialog.close()));
        dialog.open();
    }
}
