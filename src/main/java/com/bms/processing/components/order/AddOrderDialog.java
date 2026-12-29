package com.bms.processing.components.order;

import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.OrderType;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.order.PatientOrderService;
import com.bms.processing.service.order.PatientOrderService.NewOrder;
import com.bms.processing.service.sla.PrismBusinessCalendar;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.radiobutton.RadioButtonGroup;
import com.vaadin.flow.component.textfield.TextArea;
import org.springframework.security.access.AccessDeniedException;

/**
 * BMS places an order for a CD or for download links. The dialog says when Prism will have it ready (6 PM Central at the end
 * of the next business day), asks for where to send a CD, and leaves every rule to {@link PatientOrderService}.
 */
class AddOrderDialog extends Dialog {

    private final RadioButtonGroup<OrderType> type = new RadioButtonGroup<>("What do you need?");
    private final TextArea details = new TextArea("Details (optional)");
    private final TextArea delivery = new TextArea("Ship the CD to");
    private final Div due = new Div();

    AddOrderDialog(CaseRecordEntity record, OrderUi ui, Runnable onPlaced) {
        setHeaderTitle("Add order");
        setWidth("560px");
        setMaxWidth("95vw");

        type.setItems(OrderType.values());
        type.setItemLabelGenerator(t -> t == OrderType.CD ? "A CD" : "Download links (raw and processed data)");
        type.setValue(OrderType.LINKS);
        type.setId("order-type");

        details.setWidthFull();
        details.setMaxLength(PatientOrderService.MAX_TEXT);
        details.setId("order-details");

        delivery.setWidthFull();
        delivery.setMaxLength(PatientOrderService.MAX_TEXT);
        delivery.setHelperText("Name, address and a phone number for the delivery. Required for a CD.");
        delivery.setId("order-delivery");
        delivery.setVisible(false);

        due.setId("order-due-preview");
        due.getStyle().set("color", "var(--lumo-secondary-text-color)");

        type.addValueChangeListener(e -> delivery.setVisible(e.getValue() == OrderType.CD));
        showDue(ui);

        Button place = new Button("Place order", e -> {
            try {
                PatientOrderEntity order = ui.orders().create(new NewOrder(record.getId(), type.getValue(), details.getValue(), delivery.getValue()));

                UiFormat.success("Order #" + order.getId() + " placed. Prism will have it ready by " + OrderUi.central(order.getDueAt()) + ".");
                close();
                onPlaced.run();
            } catch (InvalidWorkflowTransitionException ex) {
                UiFormat.error(ex.getMessage());
            } catch (AccessDeniedException ex) {
                UiFormat.error("You are not authorized to place orders.");
            }
        });
        place.setId("place-order");
        place.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        VerticalLayout content = new VerticalLayout(type, details, delivery, due);
        content.setId("add-order-dialog");
        add(content);
        getFooter().add(new Button("Cancel", e -> close()), place);
    }

    private void showDue(OrderUi ui) {
        due.setText("Prism will have it ready by " + OrderUi.central(PrismBusinessCalendar.dueByEndOfNextBusinessDay(ui.clock().instant()))
                + " (the end of the next business day).");
    }
}
