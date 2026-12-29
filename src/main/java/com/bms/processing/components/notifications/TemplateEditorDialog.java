package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.service.notification.DefaultSeverities;
import com.bms.processing.service.notification.automation.AutomationValidationException;
import com.bms.processing.service.notification.automation.NotificationTemplateService;
import com.bms.processing.service.notification.automation.NotificationTemplateService.Draft;
import com.bms.processing.service.notification.automation.NotificationTemplateService.Preview;
import com.bms.processing.service.notification.automation.NotificationTrigger;
import com.bms.processing.service.notification.automation.TemplateRenderer;
import com.bms.processing.service.notification.automation.TemplateVariable;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.details.Details;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.html.UnorderedList;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.EmailField;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;

import java.util.Arrays;
import java.util.List;

/**
 * Creates or edits a template for one channel: an email (subject and message) or an in-app notification (a short title and a short message,
 * 10202026). The left side is the form; the right side is a live preview built from synthetic data, with
 * every problem listed in words (an unknown placeholder, a patient placeholder in a subject, HTML) and the placeholders that would come
 * out blank for the chosen event. The preview is built from text nodes, so nothing typed into a template can inject markup into the page.
 */
public class TemplateEditorDialog extends Dialog {

    private final NotificationTemplateService service;
    private final Long id;
    private final TemplateChannel channel;
    private final Runnable onSaved;

    private final TextField name = new TextField("Template name");
    private final TextField description = new TextField("Description");
    private final TextField subject = new TextField("Email subject");
    private final TextArea body = new TextArea("Email message");
    private final Checkbox active = new Checkbox("Available for rules to use", true);
    private final ComboBox<NotificationTrigger> previewAs = new ComboBox<>("Preview as");
    private final ComboBox<TemplateVariable> insert = new ComboBox<>("Insert a placeholder");
    private final Div preview = new Div();
    private final EmailField testTo = new EmailField("Send a test email to");
    private final Button save = new Button("Save template");

    public TemplateEditorDialog(NotificationTemplateService service, NotificationTemplateEntity existing, String myEmail, Runnable onSaved) {
        this(service, existing, existing == null ? TemplateChannel.EMAIL : existing.getChannel(), myEmail, onSaved);
    }

    public TemplateEditorDialog(NotificationTemplateService service, NotificationTemplateEntity existing, TemplateChannel channel, String myEmail,
                                Runnable onSaved) {
        this.service = service;
        this.id = existing == null ? null : existing.getId();
        this.channel = channel == null ? TemplateChannel.EMAIL : channel;
        this.onSaved = onSaved;
        boolean inApp = this.channel == TemplateChannel.IN_APP;

        setHeaderTitle((existing == null ? "New " : "Edit ") + (inApp ? "in-app" : "email") + " template");
        setWidth("72rem");
        setMaxWidth("96vw");
        setCloseOnOutsideClick(false);

        name.setId("nc-template-name");
        name.setWidthFull();
        name.setRequired(true);
        name.setMaxLength(100);
        description.setId("nc-template-description");
        description.setWidthFull();
        description.setMaxLength(500);
        subject.setId("nc-template-subject");
        subject.setWidthFull();
        subject.setRequired(true);
        subject.setValueChangeMode(ValueChangeMode.LAZY);
        if (inApp) {
            subject.setLabel("Notification title");
            subject.setMaxLength(TemplateRenderer.MAX_IN_APP_TITLE);
            subject.setHelperText("One short line. Never patient information.");
            body.setLabel("Notification message");
            body.setMaxLength(TemplateRenderer.MAX_IN_APP_MESSAGE);
            body.setMinHeight("7rem");
        } else {
            subject.setHelperText("A single line. Patient information is never allowed in a subject.");
        }
        body.setId("nc-template-body");
        body.setWidthFull();
        body.setMinHeight("14rem");
        body.setRequired(true);
        body.setValueChangeMode(ValueChangeMode.LAZY);
        body.setHelperText(inApp ? "Plain text, at most " + TemplateRenderer.MAX_IN_APP_LINES + " lines. Use placeholders such as {{site}}; they are filled in when the notification is created."
                : "Plain text. Use placeholders such as {{site}}; they are filled in when the email is sent.");
        active.setId("nc-template-active");

        if (existing != null) {
            name.setValue(existing.getName());
            description.setValue(existing.getDescription() == null ? "" : existing.getDescription());
            subject.setValue(existing.getSubject());
            body.setValue(existing.getBody());
            active.setValue(existing.isActive());
        }

        previewAs.setItems(NotificationTrigger.values());
        previewAs.setItemLabelGenerator(NotificationTrigger::label);
        previewAs.setPlaceholder("Any event");
        previewAs.setClearButtonVisible(true);
        previewAs.setWidthFull();
        previewAs.addValueChangeListener(e -> refreshPreview());

        insert.setItems(Arrays.stream(TemplateVariable.values()).filter(v -> inApp ? v.allowedInApp() : !v.phi()).toList());
        insert.setItemLabelGenerator(v -> v.label() + "  " + v.placeholder());
        insert.setWidthFull();
        insert.addValueChangeListener(e -> {
            if (e.getValue() != null) {
                body.setValue((body.getValue() == null ? "" : body.getValue()) + (body.isEmpty() ? "" : " ") + e.getValue().placeholder());
                insert.clear();
                body.focus();
            }
        });

        subject.addValueChangeListener(e -> refreshPreview());
        body.addValueChangeListener(e -> refreshPreview());

        preview.setId("nc-template-preview");
        preview.getElement().setAttribute("aria-live", "polite");

        VerticalLayout form = new VerticalLayout(name, description, subject, insert, body, active, placeholderHelp());
        form.setPadding(false);
        form.setSpacing(true);

        VerticalLayout side = new VerticalLayout(new H3("Preview"), new Span("Built from sample data. No real patient is used."), previewAs, preview);

        if (!inApp) {
            side.add(testPanel(myEmail));
        }

        side.setPadding(false);
        side.setSpacing(true);

        Div columns = new Div(form, side);
        columns.addClassName("nc-two");
        add(columns);

        Button cancel = new Button("Cancel", e -> close());
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        save.setId("nc-template-save");
        save.addClickListener(e -> save());
        getFooter().add(cancel, save);

        refreshPreview();
    }

    private Details placeholderHelp() {
        Div grid = new Div();
        grid.addClassName("nc-variables");

        for (TemplateVariable v : TemplateVariable.values()) {
            if (channel == TemplateChannel.IN_APP && !v.allowedInApp()) {
                continue;
            }

            Div cell = new Div();
            cell.addClassName("nc-variable");

            com.vaadin.flow.component.html.Code code = new com.vaadin.flow.component.html.Code(v.placeholder());
            cell.add(code, new Span(" " + v.description()));
            grid.add(cell);
        }

        Details details = new Details("Available placeholders", grid);
        details.setOpened(false);

        return details;
    }

    private Div testPanel(String myEmail) {
        testTo.setWidthFull();
        testTo.setId("nc-template-test-to");
        testTo.setHelperText("Only your own address, or an address approved in the installation settings.");

        if (myEmail != null) {
            testTo.setValue(myEmail);
        }

        Button send = new Button("Send test email", e -> sendTest());
        send.setId("nc-template-test-send");
        send.setEnabled(id != null);

        if (id == null) {
            send.getElement().setAttribute("title", "Save the template first");
        }

        Div panel = new Div(testTo, send);
        panel.addClassName("nc-card");
        panel.setWidthFull();

        return panel;
    }

    private Draft draft() {
        return new Draft(id, name.getValue(), description.getValue(), subject.getValue(), body.getValue(), active.getValue(), channel);
    }

    private void refreshPreview() {
        preview.removeAll();

        if (channel == TemplateChannel.IN_APP) {
            refreshInAppPreview();

            return;
        }

        Preview p = service.preview(subject.getValue(), body.getValue(), previewAs.getValue());

        Div subjectLine = new Div();
        subjectLine.addClassName("nc-preview__subject");
        subjectLine.setText("Subject: " + p.subject());

        Div text = new Div();
        text.addClassName("nc-preview");
        text.setText(p.body());

        preview.add(subjectLine, text);

        if (!p.willBeBlank().isEmpty()) {
            Div note = new Div();
            note.addClassName("nc-note");
            note.setText("For " + (previewAs.getValue() == null ? "this event" : "\"" + previewAs.getValue().label() + "\"") + " these have no value and will be left blank: "
                    + String.join(", ", p.willBeBlank()));
            preview.add(note);
        }

        if (!p.problems().isEmpty()) {
            preview.add(problems(p.problems()));
        }
    }

    /** The notification as it will appear in the bell and on the Notifications page, with the words that will be left blank and every problem. */
    private void refreshInAppPreview() {
        Preview p = service.previewInApp(subject.getValue(), body.getValue(), previewAs.getValue());
        NotificationSeverity severity = previewAs.getValue() == null ? NotificationSeverity.NORMAL : DefaultSeverities.of(previewAs.getValue().category());

        preview.add(new InAppPreview(p.subject(), p.body(), severity));

        if (!p.willBeBlank().isEmpty()) {
            Div note = new Div();
            note.addClassName("nc-note");
            note.setText("For " + (previewAs.getValue() == null ? "this event" : "\"" + previewAs.getValue().label() + "\"") + " these have no value and will be left blank: "
                    + String.join(", ", p.willBeBlank()));
            preview.add(note);
        }

        if (!p.problems().isEmpty()) {
            preview.add(problems(p.problems()));
        }
    }

    static UnorderedList problems(List<String> problems) {
        UnorderedList list = new UnorderedList();
        list.addClassName("nc-problems");
        list.getElement().setAttribute("role", "alert");
        problems.forEach(p -> list.add(new ListItem(p)));

        return list;
    }

    private void save() {
        try {
            service.save(draft());
            UiFormat.success("Template saved.");
            close();
            onSaved.run();
        } catch (AutomationValidationException ex) {
            refreshPreview();
            preview.add(problems(ex.problems()));
        } catch (org.springframework.dao.OptimisticLockingFailureException ex) {
            UiFormat.error("Someone else changed this template. Close it and open it again.");
        }
    }

    private void sendTest() {
        try {
            service.sendTest(id, testTo.getValue());
            UiFormat.success("Test email queued. It is sent in a moment.");
        } catch (AutomationValidationException ex) {
            UiFormat.error(ex.getMessage());
        }
    }

    /** For tests: lays the dialog out for a screen reader and keyboard user by focusing the first field. */
    public void focusFirst() {
        name.focus();
    }

}
