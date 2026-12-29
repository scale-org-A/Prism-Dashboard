package com.bms.processing.components;

import com.bms.processing.config.CorrectionPolicy;
import com.bms.processing.entity.CaseCorrectionEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CorrectionStatus;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.CaseCorrectionService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextArea;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Optional;

/**
 * Completed-case corrections: what state the case is in, every earlier cycle, and the actions
 * the current user is allowed to take. Authorization is enforced again in the service; the
 * buttons are only hidden here for a cleaner UI.
 */
public class CorrectionPanel extends VerticalLayout {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final CaseRecordEntity record;
    private final CaseCorrectionService correctionService;
    private final CorrectionPolicy policy;
    private final CurrentUserService currentUserService;
    private final Runnable onChange;

    public CorrectionPanel(
            CaseRecordEntity record,
            CaseCorrectionService correctionService,
            CorrectionPolicy policy,
            CurrentUserService currentUserService,
            Runnable onChange
    ) {
        this.record = record;
        this.correctionService = correctionService;
        this.policy = policy;
        this.currentUserService = currentUserService;
        this.onChange = onChange;

        setPadding(false);
        setSpacing(true);
        setWidthFull();

        build();
    }

    /** Whether the dialog should show this panel at all. */
    public static boolean isRelevant(CaseRecordEntity record, CaseCorrectionService service) {
        return record.getId() != null
                && (record.getPatientStatus() == PatientStatus.COMPLETED
                || record.getPatientStatus() == PatientStatus.REPORT_CORRECTION_REQUIRED
                || !service.findHistory(record.getId()).isEmpty());
    }

    private void build() {
        removeAll();

        List<CaseCorrectionEntity> history = correctionService.findHistory(record.getId());
        Optional<CaseCorrectionEntity> open = history.stream().filter(CaseCorrectionEntity::isOpen).findFirst();

        var authentication = SecurityContextHolder.getContext().getAuthentication();

        Span title = new Span("Corrections");
        title.getStyle().set("font-weight", "700");
        add(title);

        if (record.getCompletedDate() != null) {
            Span original = new Span("Originally completed: " + DATE_TIME.format(record.getCompletedDate())
                    + " (this date is never changed by a correction)");
            original.getStyle().set("font-size", "0.85rem").set("color", "var(--lumo-secondary-text-color)");
            add(original);
        }

        if (open.isPresent()) {
            CaseCorrectionEntity current = open.get();

            Div banner = new Div(new Span(
                    "Correction #" + current.getCorrectionNumber() + " in progress. Requested by "
                            + current.getRequestedBy() + " on " + DATE_TIME.format(current.getRequestedAt())
                            + ". Reason: " + current.getReason()
            ));
            banner.getStyle()
                    .set("background", "var(--lumo-warning-color-10pct)")
                    .set("border", "1px solid var(--lumo-warning-color-50pct)")
                    .set("border-radius", "8px")
                    .set("padding", "10px 12px")
                    .set("font-weight", "600");
            add(banner);

            if (policy.canResolve(authentication)) {
                Button complete = new Button("Complete Correction", e -> openCompleteDialog(current));
                complete.addThemeVariants(ButtonVariant.LUMO_PRIMARY, ButtonVariant.LUMO_SUCCESS);

                Button cancel = new Button("Cancel Correction", e -> openCancelDialog(current));

                add(new HorizontalLayout(complete, cancel));
            }
        } else if (record.getPatientStatus() == PatientStatus.COMPLETED && policy.canRequest(authentication)) {
            Button request = new Button("Request Correction", e -> openRequestDialog());
            add(request);
        }

        if (!history.isEmpty()) {
            Grid<CaseCorrectionEntity> grid = new Grid<>(CaseCorrectionEntity.class, false);
            grid.addColumn(CaseCorrectionEntity::getCorrectionNumber).setHeader("#").setAutoWidth(true).setFlexGrow(0);
            grid.addColumn(c -> c.getStatus().name().replace("_", " ")).setHeader("Status").setAutoWidth(true);
            grid.addColumn(c -> c.getRequestedBy() + " - " + DATE_TIME.format(c.getRequestedAt()))
                    .setHeader("Requested").setAutoWidth(true);
            grid.addColumn(CaseCorrectionEntity::getReason).setHeader("Reason").setFlexGrow(1);
            grid.addColumn(c -> c.getResolvedAt() == null ? "" : c.getResolvedBy() + " - " + DATE_TIME.format(c.getResolvedAt()))
                    .setHeader("Closed").setAutoWidth(true);
            grid.addColumn(c -> c.getResolutionNotes() == null ? "" : c.getResolutionNotes())
                    .setHeader("Resolution").setFlexGrow(1);
            grid.addColumn(c -> c.getReturnedToStatus() == null ? "" : c.getReturnedToStatus().name())
                    .setHeader("Returned To").setAutoWidth(true);
            grid.setItems(history);
            grid.setAllRowsVisible(true);
            grid.setWidthFull();
            add(grid);
        }
    }

    private void openRequestDialog() {
        TextArea reason = reasonField("Reason for correction");

        confirmDialog(
                "Request Correction",
                "The case will be reopened for correction. Its original completion date is kept. "
                        + "The request is recorded with your name and the reason.",
                List.of(reason),
                "Request Correction",
                () -> correctionService.requestCorrection(
                        record.getId(), reason.getValue(), currentUserService.getUsername()),
                "Correction requested."
        );
    }

    private void openCompleteDialog(CaseCorrectionEntity correction) {
        ComboBox<PatientStatus> returnTo = new ComboBox<>("Return case to");
        returnTo.setItems(PatientStatus.COMPLETED, PatientStatus.PROCESSED);
        returnTo.setValue(PatientStatus.COMPLETED);
        returnTo.setItemLabelGenerator(status -> status.name().charAt(0) + status.name().substring(1).toLowerCase());
        returnTo.setWidthFull();

        TextArea notes = reasonField("Resolution notes");

        confirmDialog(
                "Complete Correction #" + correction.getCorrectionNumber(),
                "Choose Processed if the corrected case must go through completion again. "
                        + "Either way the original completion date is preserved.",
                List.of(returnTo, notes),
                "Complete Correction",
                () -> correctionService.completeCorrection(
                        correction.getId(), returnTo.getValue(), notes.getValue(), currentUserService.getUsername()),
                "Correction completed."
        );
    }

    private void openCancelDialog(CaseCorrectionEntity correction) {
        TextArea notes = reasonField("Reason for cancelling");

        confirmDialog(
                "Cancel Correction #" + correction.getCorrectionNumber(),
                "The case returns to Completed. Any edits already made are not reverted.",
                List.of(notes),
                "Cancel Correction",
                () -> correctionService.cancelCorrection(
                        correction.getId(), notes.getValue(), currentUserService.getUsername()),
                "Correction cancelled."
        );
    }

    private TextArea reasonField(String label) {
        TextArea field = new TextArea(label);
        field.setWidthFull();
        field.setMinHeight("110px");
        field.setMaxLength(4000);
        field.setRequired(true);
        return field;
    }

    private void confirmDialog(
            String header,
            String explanation,
            List<? extends com.vaadin.flow.component.Component> fields,
            String confirmLabel,
            Runnable action,
            String successMessage
    ) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(header);
        dialog.setWidth("520px");

        VerticalLayout content = new VerticalLayout(new Span(explanation));
        fields.forEach(content::add);
        content.setPadding(false);
        dialog.add(content);

        Button cancel = new Button("Back", e -> dialog.close());
        Button confirm = new Button(confirmLabel);
        confirm.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        confirm.addClickListener(e -> {
            try {
                action.run();
                Notification.show(successMessage, 3000, Notification.Position.MIDDLE);
                dialog.close();
                onChange.run();
            } catch (InvalidWorkflowTransitionException ex) {
                Notification.show(ex.getMessage(), 4000, Notification.Position.MIDDLE)
                        .addThemeVariants(NotificationVariant.LUMO_ERROR);
            } catch (org.springframework.security.access.AccessDeniedException ex) {
                Notification.show("You are not authorized to do that.", 4000, Notification.Position.MIDDLE)
                        .addThemeVariants(NotificationVariant.LUMO_ERROR);
            }
        });

        dialog.getFooter().add(cancel, confirm);
        dialog.open();
    }
}
