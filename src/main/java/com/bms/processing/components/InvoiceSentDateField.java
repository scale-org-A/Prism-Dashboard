package com.bms.processing.components;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;

import java.time.LocalDate;

/**
 * The one Invoice Sent control. Every place that shows it (Processed list, Completed list, ...) uses this
 * class, so they all edit the same underlying field through the same service call, under the same
 * permission rule (administrators and BMS staff may edit; everyone else sees it read-only).
 *
 * If saving fails the previous value is put back, so the screen never shows a date that was not stored.
 */
public class InvoiceSentDateField extends DatePicker {

    private boolean restoring;

    public InvoiceSentDateField(
            CaseRecordEntity record,
            CaseRecordService caseRecordService,
            CurrentUserService currentUserService,
            Runnable afterChange
    ) {
        setValue(record.getInvoiceSentDate());
        setWidth("150px");

        boolean canEdit = currentUserService.isAdmin() || currentUserService.isBms();

        setReadOnly(!canEdit || record.isPendingDeletion());

        if (!canEdit) {
            return;
        }

        addValueChangeListener(event -> {
            if (restoring) {
                return;
            }

            LocalDate previous = event.getOldValue();

            try {
                caseRecordService.updateInvoiceSentDate(
                        record,
                        event.getValue(),
                        currentUserService.getUsername()
                );

                if (afterChange != null) {
                    afterChange.run();
                }

            } catch (InvalidWorkflowTransitionException ex) {
                restoring = true;
                try {
                    setValue(previous);
                } finally {
                    restoring = false;
                }

                Notification.show(ex.getMessage(), 4000, Notification.Position.MIDDLE)
                        .addThemeVariants(NotificationVariant.LUMO_ERROR);
            }
        });
    }
}
