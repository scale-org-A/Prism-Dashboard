package com.bms.processing.components.order;

import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import org.springframework.security.access.AccessDeniedException;

import java.util.List;

/**
 * The Orders tab of Patient Details: the patient's orders, and (for BMS and administrators) Add order. Opening an order
 * shows its details and the actions the signed-in person can take. The tab replaces a separate Orders page.
 */
public class OrdersPanel extends VerticalLayout {

    private final CaseRecordEntity record;
    private final OrderUi ui;
    private final Grid<PatientOrderEntity> grid = new Grid<>(PatientOrderEntity.class, false);
    private final Div empty = new Div(new Span("This patient has no orders."));

    public OrdersPanel(CaseRecordEntity record, OrderUi ui) {
        this.record = record;
        this.ui = ui;

        setPadding(false);
        setSpacing(true);
        setWidthFull();
        setId("orders-panel");

        H4 heading = new H4("Orders");
        heading.getStyle().set("margin", "0");

        Button add = new Button("Add order", e -> new AddOrderDialog(record, ui, this::refresh).open());
        add.setId("add-order");
        add.addThemeVariants(ButtonVariant.LUMO_PRIMARY, ButtonVariant.LUMO_SMALL);
        add.setVisible(ui.mayRequest());
        add.setEnabled(!record.isPendingDeletion());

        if (record.isPendingDeletion()) {
            add.getElement().setAttribute("title", "This patient is pending deletion.");
        }

        HorizontalLayout top = new HorizontalLayout(heading, add);
        top.setAlignItems(FlexComponent.Alignment.CENTER);
        top.setWidthFull();
        top.expand(heading);

        Span intro = new Span("A CD or download links for this patient. Prism prepares an order by 6 PM Central at the end of the next "
                + "business day; BMS completes it once it has been delivered.");
        intro.getStyle().set("color", "var(--lumo-secondary-text-color)");

        grid.setId("orders-grid");
        grid.addThemeVariants(GridVariant.LUMO_COMPACT, GridVariant.LUMO_ROW_STRIPES);
        grid.addColumn(o -> "#" + o.getId()).setHeader("Order").setAutoWidth(true).setFlexGrow(0);
        grid.addColumn(o -> o.getOrderType().label()).setHeader("Type").setAutoWidth(true);
        grid.addComponentColumn(o -> {
            Div cell = new Div(OrderUi.statusBadge(o.getStatus()));

            if (o.isOverdue(ui.clock().instant())) {
                cell.add(new Span(" "), OrderUi.overdueBadge());
            }

            return cell;
        }).setHeader("Status").setAutoWidth(true);
        grid.addColumn(o -> UiFormat.dateTime(o.getRequestedAt()) + " by " + o.getRequestedByName()).setHeader("Requested").setAutoWidth(true).setFlexGrow(1);
        grid.addColumn(o -> o.getStatus().isWithPrism() ? OrderUi.central(o.getDueAt()) : "—").setHeader("Prism due").setAutoWidth(true);
        grid.addColumn(o -> o.getClaimedByName() == null || !o.getStatus().isWithPrism() ? "—" : o.getClaimedByName()).setHeader("Assigned to").setAutoWidth(true);
        grid.setAllRowsVisible(true);
        grid.addItemClickListener(e -> new OrderDialog(e.getItem().getId(), record, ui, this::refresh).open());

        add(top, intro, empty, grid);

        refresh();
    }

    private List<PatientOrderEntity> shown = List.of();

    /**
     * 10202026 Selects the order a link is about, in this patient's list. Only selects: nothing about the order changes. False when this
     * patient has no such order (it was removed, or belongs to somebody else), so the caller can say so.
     */
    public boolean focusOrder(Long orderId) {
        for (int i = 0; i < shown.size(); i++) {
            if (shown.get(i).getId().equals(orderId)) {
                grid.select(shown.get(i));
                grid.scrollToIndex(i);
                grid.getElement().setAttribute("data-focused-order", String.valueOf(orderId));

                return true;
            }
        }

        return false;
    }

    public void refresh() {
        List<PatientOrderEntity> orders;

        try {
            orders = ui.orders().forCase(record.getId());
        } catch (AccessDeniedException ex) {
            orders = List.of();
        }

        shown = orders;
        grid.setItems(orders);
        grid.setVisible(!orders.isEmpty());
        empty.setVisible(orders.isEmpty());

        // read by the browser tests: how many orders and how many are open
        grid.getElement().setAttribute("data-rows", String.valueOf(orders.size()));
        grid.getElement().setAttribute("data-open", String.valueOf(orders.stream().filter(o -> o.getStatus().isOpen()).count()));
    }
}
