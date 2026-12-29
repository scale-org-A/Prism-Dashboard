package com.bms.processing.components.order;

import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderEventEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.model.OrderFileKind;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.OrderType;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.order.PatientOrderService;
import com.bms.processing.service.order.PatientOrderService.Shipment;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.datepicker.DatePicker;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.grid.Grid;
import com.vaadin.flow.component.grid.GridVariant;
import com.vaadin.flow.component.html.Anchor;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.FlexComponent;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.upload.Upload;
import com.vaadin.flow.server.streams.UploadEvent;
import com.vaadin.flow.server.streams.UploadHandler;
import org.springframework.security.access.AccessDeniedException;

import java.io.IOException;
import java.io.InputStream;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import java.util.function.Supplier;

/**
 * One order: its details, what Prism did, the CD shipment or the ZIP files, the shares, the history, and the actions the
 * signed-in person can take in its current state. Buttons are a courtesy; {@link PatientOrderService} decides.
 *
 * Nothing here builds a link to the storage: files are downloaded through the existing download endpoint, which checks
 * the order's rules and writes an audit line.
 */
class OrderDialog extends Dialog {

    private static final Map<String, String> EVENTS = Map.ofEntries(
            Map.entry("CREATED", "Order placed"), Map.entry("CLAIMED", "Assigned to a Prism user"), Map.entry("RELEASED", "Released"),
            Map.entry("BLOCKED", "Issue reported"), Map.entry("UNBLOCKED", "Issue resolved"), Map.entry("SHIPMENT_RECORDED", "Shipment recorded"),
            Map.entry("FILE_ADDED", "File added"), Map.entry("FILE_REMOVED", "File removed"),
            Map.entry("FILES_REMOVED", "Files removed (retention)"), Map.entry("READY_FOR_BMS", "Sent to BMS"),
            Map.entry("COMPLETED", "Completed"), Map.entry("CANCELLED", "Cancelled"));

    private final Long orderId;
    private final CaseRecordEntity record;
    private final OrderUi ui;
    private final Runnable onChange;
    private final VerticalLayout body = new VerticalLayout();

    private PatientOrderEntity order;

    /** Reads the shipment form as it is on screen; null while no editable form is shown. */
    private Supplier<Shipment> shipmentForm;

    /** What was typed into the shipment form when an action was refused, so the form is rebuilt with it instead of empty. */
    private Shipment shipmentDraft;

    OrderDialog(Long orderId, CaseRecordEntity record, OrderUi ui, Runnable onChange) {
        this.orderId = orderId;
        this.record = record;
        this.ui = ui;
        this.onChange = onChange;

        setWidth("820px");
        setMaxWidth("95vw");
        setMaxHeight("92vh");
        body.setId("order-dialog"); // on the content: the dialog element itself has no size, so it is never "visible"
        body.setPadding(false);
        body.setSpacing(true);
        add(body);
        getFooter().add(new Button("Close", e -> close()));

        render();
    }

    // ------------------------------------------------------------ rendering

    private void render() {
        body.removeAll();
        shipmentForm = null;

        try {
            order = ui.orders().get(orderId).orElse(null);
        } catch (AccessDeniedException ex) {
            order = null;
        }

        if (order == null) {
            setHeaderTitle("Order");
            body.add(new Span("This order is not available."));

            return;
        }

        setHeaderTitle(order.getOrderType().label() + " order #" + order.getId());

        Div status = new Div(OrderUi.statusBadge(order.getStatus()));
        status.setId("order-status");
        status.getElement().setAttribute("data-status", order.getStatus().name());

        if (order.isOverdue(ui.clock().instant())) {
            status.add(new Span(" "), OrderUi.overdueBadge());
        }

        body.add(status);

        if (order.getStatus() == OrderStatus.BLOCKED) {
            Div blocked = new Div(new Span("Issue reported: " + order.getBlockedReason()));
            blocked.setId("order-blocked-reason");
            // the theme's own attention card (surface, text and a warning edge in both themes), not a literal colour
            blocked.addClassNames("prism-card", "prism-card--attention");
            body.add(blocked);
        }

        body.add(details());

        if (order.getOrderType() == OrderType.CD) {
            body.add(shipment());
        } else {
            body.add(filesSection());
        }

        body.add(actions());

        if (order.getOrderType() == OrderType.LINKS) {
            Component shares = sharesSection();

            if (shares != null) {
                body.add(shares);
            }
        }

        body.add(historySection());
    }

    private Component details() {
        VerticalLayout box = new VerticalLayout();
        box.setPadding(false);
        box.setSpacing(false);

        box.add(row("Requested", UiFormat.dateTime(order.getRequestedAt()) + " by " + order.getRequestedByName()));
        box.add(row("Prism due", OrderUi.central(order.getDueAt())));

        if (order.getClaimedByName() != null && order.getStatus().isWithPrism()) {
            box.add(row("Assigned to", order.getClaimedByName()));
        }

        if (order.getReadyAt() != null) {
            box.add(row("Sent to BMS", OrderUi.central(order.getReadyAt()) + " by " + order.getReadyByName()
                    + (Boolean.TRUE.equals(order.prismMetDeadline()) ? " (on time)" : " (after the deadline)")));
        }

        if (order.getCompletedAt() != null) {
            box.add(row("Completed", OrderUi.central(order.getCompletedAt()) + " by " + order.getCompletedByName()));
        }

        if (order.getCancelledAt() != null) {
            box.add(row("Cancelled", OrderUi.central(order.getCancelledAt()) + " by " + order.getCancelledByName() + ": " + order.getCancelReason()));
        }

        if (order.getRequestDetails() != null) {
            box.add(row("Details", order.getRequestDetails()));
        }

        if (order.getDeliveryInfo() != null) {
            box.add(row("Ship to", order.getDeliveryInfo()));
        }

        return box;
    }

    private static Component row(String label, String value) {
        Span name = new Span(label + ": ");
        name.getStyle().set("font-weight", "600");

        Span text = new Span(value);
        text.getStyle().set("white-space", "pre-wrap");

        return new Div(name, text);
    }

    // ------------------------------------------------------------ CD

    private Component shipment() {
        VerticalLayout box = new VerticalLayout();
        box.setPadding(false);
        box.setSpacing(false);
        box.add(heading("Shipment"));

        boolean editable = order.getStatus() == OrderStatus.IN_PROGRESS && ui.mayWork(order);

        if (!editable) {
            box.add(order.getCarrier() == null
                    ? new Span(order.getStatus().isWithPrism() ? "Not shipped yet." : "No shipment was recorded.")
                    : new Div(row("Carrier", order.getCarrier()), row("Tracking number", order.getTrackingNumber()),
                            row("Shipped", UiFormat.date(order.getShippedOn())),
                            order.getShipmentNotes() == null ? new Span() : row("Notes", order.getShipmentNotes())));

            return box;
        }

        // 10162026 what was typed and refused comes back as typed; otherwise the form shows what is stored
        Shipment seed = shipmentDraft != null ? shipmentDraft
                : new Shipment(order.getCarrier(), order.getTrackingNumber(),
                        order.getShippedOn() == null ? LocalDate.now(ui.clock()) : order.getShippedOn(), order.getShipmentNotes());

        TextField carrier = new TextField("Carrier");
        carrier.setId("shipment-carrier");
        carrier.setValue(seed.carrier() == null ? "" : seed.carrier());
        carrier.setMaxLength(100);

        TextField tracking = new TextField("Tracking number");
        tracking.setId("shipment-tracking");
        tracking.setValue(seed.trackingNumber() == null ? "" : seed.trackingNumber());
        tracking.setMaxLength(100);

        DatePicker shipped = new DatePicker("Shipped on");
        shipped.setId("shipment-date");
        shipped.setValue(seed.shippedOn());

        TextArea notes = new TextArea("Notes (optional)");
        notes.setId("shipment-notes");
        notes.setValue(seed.notes() == null ? "" : seed.notes());
        notes.setWidthFull();

        shipmentForm = () -> new Shipment(carrier.getValue(), tracking.getValue(), shipped.getValue(), notes.getValue());

        Button save = new Button("Save shipment", e -> run("Shipment saved.", () ->
                ui.orders().saveShipment(order.getId(), order.getVersion(), shipmentForm.get())));
        save.setId("order-save-shipment");

        HorizontalLayout fields = new HorizontalLayout(carrier, tracking, shipped);
        fields.setWidthFull();

        box.add(fields, notes, save);

        return box;
    }

    // ------------------------------------------------------------ LINKS

    private Component filesSection() {
        VerticalLayout box = new VerticalLayout();
        box.setPadding(false);
        box.setSpacing(true);
        box.add(heading("Files"));

        boolean sees = ui.mayFulfil() || order.getStatus().isDeliverable();

        if (!sees) {
            box.add(new Span("Prism is preparing the files. They appear here when the order is sent to BMS."));

            return box;
        }

        boolean editable = order.getStatus() == OrderStatus.IN_PROGRESS && ui.mayWork(order);
        List<PatientOrderFileEntity> links = ui.orders().files(order.getId());

        if (links.isEmpty()) {
            box.add(new Span("No files have been added yet."));
        }

        for (PatientOrderFileEntity link : links) {
            box.add(fileRow(link, editable));
        }

        if (editable) {
            box.add(new Span("Upload one raw and one processed ZIP (up to " + (ui.files().getMaxZipBytes() / (1024L * 1024L))
                    + " MB each). The ZIP is stored as it is; its list of files is checked, nothing is extracted."));
            box.add(new HorizontalLayout(uploader(OrderFileKind.RAW, "upload-raw"), uploader(OrderFileKind.PROCESSED, "upload-processed")));
        }

        return box;
    }

    private Component fileRow(PatientOrderFileEntity link, boolean editable) {
        HorizontalLayout line = new HorizontalLayout();
        line.setAlignItems(FlexComponent.Alignment.CENTER);
        line.setId("order-file-" + link.getId());
        line.getElement().setAttribute("data-kind", link.getKind().name());

        Span kind = new Span(link.getKind().label());
        kind.getStyle().set("font-weight", "600");
        line.add(kind);

        if (link.getPurgedAt() != null) {
            line.add(new Span("Removed under the retention policy on " + UiFormat.dateTime(link.getPurgedAt())));

            return line;
        }

        PatientFileEntity file = ui.files().patientFile(link.getPatientFileId()).orElse(null);

        line.add(new Span(file == null ? "(missing)" : file.getOriginalFileName() + " (" + size(file.getFileSize()) + ")"));
        line.add(new Span("added by " + link.getUploadedBy()));

        if (file != null && order.getStatus() != OrderStatus.CANCELLED) {
            Anchor download = new Anchor("/patient-files/" + file.getId() + "/download", "Download");
            download.getElement().setAttribute("download", true);
            download.addClassName("order-file-download");
            line.add(download);
        }

        if (editable) {
            Button remove = new Button("Remove", e -> {
                try {
                    ui.files().removeFile(link.getId());
                    UiFormat.success("File removed.");
                    render();
                    onChange.run();
                } catch (InvalidWorkflowTransitionException ex) {
                    UiFormat.error(ex.getMessage());
                } catch (AccessDeniedException ex) {
                    UiFormat.error("You are not authorized to do that.");
                }
            });
            remove.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
            remove.addClassName("order-file-remove");
            line.add(remove);
        }

        return line;
    }

    private Component uploader(OrderFileKind kind, String id) {
        long max = ui.files().getMaxZipBytes();

        UploadHandler handler = new UploadHandler() {
            @Override
            public void handleUploadRequest(UploadEvent event) throws IOException {
                UI current = event.getUI();
                String name = event.getFileName();

                try (InputStream in = event.getInputStream()) {
                    ui.files().uploadZip(orderId, kind, name, in);

                    current.access(() -> {
                        UiFormat.success(kind.label() + " ZIP added.");
                        render();
                        onChange.run();
                    });
                } catch (IllegalArgumentException | InvalidWorkflowTransitionException ex) {
                    current.access(() -> UiFormat.error(ex.getMessage()));
                } catch (AccessDeniedException ex) {
                    current.access(() -> UiFormat.error("You are not authorized to do that."));
                } catch (IOException | RuntimeException ex) {
                    current.access(() -> UiFormat.error("The file could not be saved."));
                }
            }

            @Override
            public long getFileSizeMax() {
                return max;
            }

            @Override
            public long getFileCountMax() {
                return 1;
            }

            @Override
            public long getRequestSizeMax() {
                return max + 1024 * 1024;
            }
        };

        Upload upload = new Upload(handler);
        upload.setId(id);
        upload.setAcceptedFileTypes(".zip", "application/zip");
        upload.setMaxFiles(1);
        upload.setMaxFileSize((int) Math.min(max, Integer.MAX_VALUE));
        upload.setDropLabel(new Span(kind.label() + " ZIP"));

        return upload;
    }

    // ------------------------------------------------------------ actions

    private Component actions() {
        HorizontalLayout bar = new HorizontalLayout();
        bar.setId("order-actions");
        bar.setWidthFull();
        bar.getStyle().set("flex-wrap", "wrap");

        OrderStatus status = order.getStatus();

        if (status == OrderStatus.REQUESTED && ui.mayFulfil()) {
            bar.add(action("order-claim", "Assign to Me", ButtonVariant.LUMO_PRIMARY,
                    () -> run("The order is assigned to you.", () -> ui.orders().claim(order.getId(), order.getVersion()))));
        }

        if (status == OrderStatus.IN_PROGRESS && ui.mayWork(order)) {
            bar.add(action("order-submit", "Submit to BMS", ButtonVariant.LUMO_PRIMARY,
                    () -> run("The order was sent to BMS.", () -> ui.orders().submitToBms(order.getId(), order.getVersion(),
                            order.getOrderType() == OrderType.CD && shipmentForm != null ? shipmentForm.get() : null))));
            bar.add(action("order-release", "Release", null,
                    () -> run("Order released.", () -> ui.orders().release(order.getId(), order.getVersion()))));
        }

        if ((status == OrderStatus.REQUESTED && ui.mayFulfil()) || (status == OrderStatus.IN_PROGRESS && ui.mayWork(order))) {
            // the order's existing block: the order stops, says why, and BMS is told (see PatientOrderService.block)
            bar.add(action("order-block", "Report Issue", null, this::askIssue));
        }

        if (status == OrderStatus.BLOCKED && ui.mayFulfil()) {
            bar.add(action("order-unblock", "Resolve Issue", ButtonVariant.LUMO_PRIMARY,
                    () -> run("The issue is resolved.", () -> ui.orders().unblock(order.getId(), order.getVersion()))));
        }

        if (status == OrderStatus.READY_FOR_BMS && ui.mayRequest()) {
            bar.add(action("order-complete", "Complete order", ButtonVariant.LUMO_PRIMARY,
                    () -> run("Order completed.", () -> ui.orders().complete(order.getId(), order.getVersion()))));
        }

        if (order.getOrderType() == OrderType.LINKS && status.isDeliverable() && ui.mayRequest()
                && !ui.files().availableFiles(order.getId()).isEmpty()) {
            bar.add(action("order-share", "Share files…", null, () -> new OrderShareDialog(record, order, ui, this::render).open()));
        }

        if (ui.mayCancel(order)) {
            bar.add(action("order-cancel", "Cancel order…", ButtonVariant.LUMO_ERROR, () -> askReason("Cancel order", "Why is the order cancelled?",
                    "Cancel order", "Say why the order is cancelled.",
                    reason -> run("Order cancelled.", () -> ui.orders().cancel(order.getId(), order.getVersion(), reason)))));
        }

        return bar;
    }

    private static Button action(String id, String text, ButtonVariant variant, Runnable click) {
        Button button = new Button(text, e -> click.run());
        button.setId(id);

        if (variant != null) {
            button.addThemeVariants(variant);
        }

        return button;
    }

    private void run(String success, Supplier<PatientOrderEntity> action) {
        try {
            action.get();
            shipmentDraft = null;
            UiFormat.success(success);
            render();
            onChange.run();
        } catch (InvalidWorkflowTransitionException ex) {
            UiFormat.error(ex.getMessage());
            // someone else may have changed it: show what it is now, but keep what was typed into the shipment form
            shipmentDraft = shipmentForm == null ? null : shipmentForm.get();
            render();
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not authorized to do that.");
        }
    }

    /** The issue-entry dialog: what is wrong with the order. Reporting it blocks the order, as before, until it is resolved. */
    private void askIssue() {
        Dialog ask = new Dialog();
        ask.setHeaderTitle("Report an issue");
        ask.setWidth("460px");

        Span note = new Span("The order is paused and BMS is told until the issue is resolved. Do not enter patient details.");
        note.setId("order-issue-note");
        note.addClassName("prism-muted");

        TextArea issue = new TextArea("What is the issue?");
        issue.setId("order-issue");
        issue.setWidthFull();
        issue.setMaxLength(PatientOrderService.MAX_REASON);
        issue.setHelperText("For example: the study is still transferring, or the delivery address is incomplete.");

        Button ok = new Button("Report Issue", e -> {
            if (issue.getValue() == null || issue.getValue().trim().length() < 3) {
                UiFormat.error("Describe the issue.");

                return;
            }

            ask.close();
            run("The issue was reported.", () -> ui.orders().block(order.getId(), order.getVersion(), issue.getValue()));
        });
        ok.setId("order-issue-confirm");
        ok.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        ask.add(new VerticalLayout(note, issue));
        ask.getFooter().add(new Button("Back", e -> ask.close()), ok);
        ask.open();
    }

    /** Asks for a reason and stays open until one is given, so what was typed is not lost to a refusal. */
    private void askReason(String title, String label, String confirm, String missing, Consumer<String> then) {
        Dialog ask = new Dialog();
        ask.setHeaderTitle(title);
        ask.setWidth("460px");

        TextArea reason = new TextArea(label);
        reason.setId("order-reason");
        reason.setWidthFull();
        reason.setMaxLength(PatientOrderService.MAX_REASON);

        Button ok = new Button(confirm, e -> {
            if (reason.getValue() == null || reason.getValue().trim().length() < 3) {
                UiFormat.error(missing);

                return;
            }

            ask.close();
            then.accept(reason.getValue());
        });
        ok.setId("order-reason-confirm");
        ok.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        ask.add(reason);
        ask.getFooter().add(new Button("Back", e -> ask.close()), ok);
        ask.open();
    }

    // ------------------------------------------------------------ shares and history

    private Component sharesSection() {
        List<CaseSecureShareEntity> shares;

        try {
            shares = ui.files().sharesOf(order.getId());
        } catch (AccessDeniedException ex) {
            return null;
        }

        if (shares.isEmpty()) {
            return null;
        }

        VerticalLayout box = new VerticalLayout();
        box.setPadding(false);
        box.setSpacing(false);
        box.add(heading("Secure shares"));

        Grid<CaseSecureShareEntity> grid = new Grid<>(CaseSecureShareEntity.class, false);
        grid.setId("order-shares");
        grid.addThemeVariants(GridVariant.LUMO_COMPACT);
        grid.addColumn(CaseSecureShareEntity::getRecipientName).setHeader("Recipient").setAutoWidth(true);
        grid.addColumn(s -> s.getExpiresAt() == null ? "" : s.getExpiresAt().toLocalDate().toString()).setHeader("Expires").setAutoWidth(true);
        grid.addColumn(s -> s.getDownloadCount() == null ? 0 : s.getDownloadCount()).setHeader("Downloads").setAutoWidth(true);
        grid.addColumn(ui::shareStatus).setHeader("Status").setAutoWidth(true);
        grid.addComponentColumn(s -> {
            Button revoke = new Button("Revoke", e -> {
                try {
                    ui.shares().revokeShare(s.getId(), ui.currentUser().getUsername());
                    UiFormat.success("Secure share revoked.");
                    render();
                } catch (AccessDeniedException ex) {
                    UiFormat.error("You are not authorized to do that.");
                } catch (RuntimeException ex) {
                    UiFormat.error("The share could not be revoked.");
                }
            });
            revoke.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_ERROR);
            revoke.setEnabled(ui.shares().isActive(s));

            return revoke;
        }).setHeader("").setAutoWidth(true).setFlexGrow(0);
        grid.setItems(shares);
        grid.setAllRowsVisible(true);
        box.add(grid);

        return box;
    }

    private Component historySection() {
        VerticalLayout box = new VerticalLayout();
        box.setPadding(false);
        box.setSpacing(false);
        box.add(heading("History"));

        Grid<PatientOrderEventEntity> grid = new Grid<>(PatientOrderEventEntity.class, false);
        grid.setId("order-history");
        grid.addThemeVariants(GridVariant.LUMO_COMPACT, GridVariant.LUMO_ROW_STRIPES);
        grid.addColumn(e -> UiFormat.dateTime(e.getCreatedAt())).setHeader("When").setAutoWidth(true);
        grid.addColumn(e -> EVENTS.getOrDefault(e.getEventType(), e.getEventType())).setHeader("What").setAutoWidth(true);
        grid.addColumn(PatientOrderEventEntity::getActor).setHeader("Who").setAutoWidth(true);
        grid.addColumn(e -> e.getNote() == null ? "" : e.getNote()).setHeader("Note").setFlexGrow(1);
        grid.setItems(ui.orders().history(order.getId()));
        grid.setAllRowsVisible(true);
        box.add(grid);

        return box;
    }

    private static Component heading(String text) {
        H4 h = new H4(text);
        h.getStyle().set("margin", "0.5rem 0 0.25rem 0");

        return h;
    }

    private static String size(Long bytes) {
        if (bytes == null) {
            return "?";
        }

        if (bytes < 1024 * 1024) {
            return Math.max(1, bytes / 1024) + " KB";
        }

        return String.format("%.1f MB", bytes / (1024.0 * 1024.0));
    }
}
