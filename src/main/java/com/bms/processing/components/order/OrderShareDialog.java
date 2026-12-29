package com.bms.processing.components.order;

import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.service.SecureShareDeliveryException;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.EmailField;
import com.vaadin.flow.component.textfield.TextField;
import org.springframework.security.access.AccessDeniedException;

import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;

/**
 * BMS shares the ZIP files of an order with its recipient through the existing secure share: the recipient gets an emailed
 * link and a separate verification code, the share expires, and every use is audited. Only the files of this order can be
 * chosen here, and the service checks again that they belong to a handed-over order of this patient.
 */
class OrderShareDialog extends Dialog {

    OrderShareDialog(CaseRecordEntity record, PatientOrderEntity order, OrderUi ui, Runnable onShared) {
        setHeaderTitle("Share order files");
        setWidth("600px");
        setMaxWidth("95vw");

        TextField name = new TextField("Recipient name");
        name.setId("share-recipient-name");
        name.setWidthFull();

        EmailField email = new EmailField("Recipient email");
        email.setId("share-recipient-email");
        email.setWidthFull();

        DatePicker expires = new DatePicker("Expires");
        expires.setId("share-expires");
        expires.setValue(LocalDate.now(ui.clock()).plusDays(7));
        expires.setMin(LocalDate.now(ui.clock()));
        expires.setWidthFull();

        Checkbox allowView = new Checkbox("Allow view", true);
        Checkbox allowDownload = new Checkbox("Allow download", true);

        List<PatientFileEntity> files = ui.files().availableFiles(order.getId()).stream()
                .map(PatientOrderFileEntity::getPatientFileId)
                .map(id -> ui.files().patientFile(id).orElse(null))
                .filter(f -> f != null)
                .toList();

        Grid<PatientFileEntity> grid = new Grid<>(PatientFileEntity.class, false);
        grid.setId("share-files");
        grid.setSelectionMode(Grid.SelectionMode.MULTI);
        grid.addColumn(PatientFileEntity::getOriginalFileName).setHeader("File");
        grid.setItems(files);
        grid.setAllRowsVisible(true);
        grid.asMultiSelect().select(files.toArray(PatientFileEntity[]::new));

        Button create = new Button("Create and email share", e -> {
            if (name.isEmpty() || email.isEmpty() || email.isInvalid()) {
                UiFormat.error("Enter the recipient's name and a valid email address.");

                return;
            }

            if (expires.getValue() == null) {
                UiFormat.error("Choose when the share expires.");

                return;
            }

            if (grid.getSelectedItems().isEmpty()) {
                UiFormat.error("Select at least one file.");

                return;
            }

            try {
                ui.shares().createAndSendShare(record, name.getValue(), email.getValue(), new HashSet<>(grid.getSelectedItems()),
                        expires.getValue().plusDays(1).atStartOfDay(), allowView.getValue(), allowDownload.getValue(), null,
                        ui.currentUser().getUsername());

                UiFormat.success("The secure link was emailed to the recipient. The verification code is sent when they open it.");
                close();
                onShared.run();
            } catch (AccessDeniedException ex) {
                UiFormat.error("You are not authorized to share these files.");
            } catch (SecureShareDeliveryException ex) {
                UiFormat.error("The email could not be sent, so no share was created. Try again later.");
            } catch (IllegalArgumentException ex) {
                UiFormat.error(ex.getMessage());
            }
        });
        create.setId("share-create");
        create.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        VerticalLayout content = new VerticalLayout(name, email, expires, new HorizontalLayout(allowView, allowDownload),
                new Span("Files"), grid);
        content.setPadding(false);
        content.setId("order-share-dialog");

        add(content);
        getFooter().add(new Button("Cancel", e -> close()), create);
    }
}
