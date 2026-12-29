package com.bms.processing.components.notifications;

import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.OrderType;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.service.notification.DefaultSeverities;
import com.bms.processing.service.notification.automation.TemplateRenderer;
import com.bms.processing.model.Vendor;
import com.bms.processing.service.notification.automation.AutomationValidationException;
import com.bms.processing.service.notification.automation.NotificationRuleService;
import com.bms.processing.service.notification.automation.NotificationRuleService.Draft;
import com.bms.processing.service.notification.automation.NotificationRuleService.Preview;
import com.bms.processing.service.notification.automation.NotificationTemplateService;
import com.bms.processing.service.notification.automation.NotificationTrigger;
import com.bms.processing.service.notification.automation.RecipientRef;
import com.bms.processing.service.notification.automation.RuleCondition;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.combobox.MultiSelectComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H3;
import com.vaadin.flow.component.html.ListItem;
import com.vaadin.flow.component.html.OrderedList;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.select.Select;
import com.vaadin.flow.component.textfield.IntegerField;
import com.vaadin.flow.component.textfield.TextArea;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.data.value.ValueChangeMode;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * The guided editor for a notification rule, in six steps an administrator can follow without knowing any internal code:
 * <ol>
 *   <li>Name: what to call it and what it is for</li>
 *   <li>When: the event, in plain words, and the optional filters that fit that event</li>
 *   <li>Who: the recipients, with saved groups, roles, organizations and outside addresses</li>
 *   <li>How: in the app, by email, and an optional escalation</li>
 *   <li>Content (10202026): what each channel says, separately. The email: a template, or words written for this rule. The in-app
 *       notification: its own template, or its own title and message. Neither is copied from the other, and each has a live preview</li>
 *   <li>Review: the rule as a sentence, exactly who would be told, and every problem, before it is switched on</li>
 * </ol>
 * Nothing here decides what is allowed; the service validates the same draft again when it is saved.
 */
public class RuleWizardDialog extends Dialog {

    private static final String[] STEPS = {"Name", "When", "Who", "How", "Content", "Review"};
    private static final int CONTENT_STEP = 4;

    private final NotificationRuleService service;
    private final NotificationDirectory directory;
    private final Long ruleId;
    private final Long expectedVersion;
    private final Runnable onSaved;
    private final boolean wasEnabled;

    private final TextField name = new TextField("Rule name");
    private final TextField description = new TextField("What is it for? (optional)");
    private final ComboBox<NotificationTrigger> trigger = new ComboBox<>("What should cause the notification?");
    private final Div triggerHelp = new Div();
    private final MultiSelectComboBox<String> sites = new MultiSelectComboBox<>("Only for these sites (empty: every site)");
    private final Select<String> orderType = new Select<>();
    private final Select<String> vendor = new Select<>();
    private final IntegerField approachingHours = new IntegerField("Warn this many operating hours before the deadline");
    private final RecipientPicker recipients;
    private final Checkbox inApp = new Checkbox("In the app (the bell and the Notifications page)", true);
    private final Checkbox email = new Checkbox("By email");
    private final ComboBox<NotificationTemplateEntity> template = new ComboBox<>("Email template");
    private final Checkbox emailOwn = new Checkbox("Write the subject and message for this rule only");
    private final TextField emailSubject = new TextField("Email subject");
    private final TextArea emailBody = new TextArea("Email message");
    private final Div emailPreview = new Div();
    private final Div emailSection = new Div();
    private final ComboBox<NotificationTemplateEntity> inAppTemplate = new ComboBox<>("In-app template (optional)");
    private final Checkbox inAppOwn = new Checkbox("Write the title and message for this rule only");
    private final TextField inAppTitle = new TextField("Notification title");
    private final TextArea inAppMessage = new TextArea("Notification message");
    private final Div inAppPreview = new Div();
    private final Div inAppSection = new Div();
    private final Div contentNote = new Div();
    private final Checkbox escalate = new Checkbox("If nobody acknowledges it in time, also tell others");
    private final IntegerField escalateMinutes = new IntegerField("Escalate after (minutes)");
    private final RecipientPicker escalationRecipients;
    private final Checkbox switchOn = new Checkbox("Switch the rule on now");
    private final Div review = new Div();

    private final List<Div> pages = new ArrayList<>();
    private final OrderedList stepper = new OrderedList();
    private final Button back = new Button("Back");
    private final Button next = new Button("Next");
    private final Button save = new Button("Save rule");
    private int step = 0;

    public RuleWizardDialog(NotificationRuleService service, NotificationTemplateService templates, NotificationDirectory directory, Draft existing,
                            Runnable onSaved) {
        this.service = service;
        this.directory = directory;
        this.ruleId = existing == null ? null : existing.id();
        this.expectedVersion = existing == null ? null : existing.expectedVersion();
        this.onSaved = onSaved;
        this.wasEnabled = existing != null && existing.enabled();
        this.recipients = new RecipientPicker(directory, true);
        this.escalationRecipients = new RecipientPicker(directory, true);

        setHeaderTitle(existing == null ? "Create notification rule" : "Edit notification rule");
        setWidth("60rem");
        setMaxWidth("96vw");
        setCloseOnOutsideClick(false);

        configureFields();

        pages.add(page(new H3("Name the rule"), note("Choose a name people will recognise, for example \"Tell BMS when an order is ready\"."), name, description));
        pages.add(page(new H3("When should it happen?"), trigger, triggerHelp, conditionFields()));
        pages.add(page(new H3("Who should be told?"),
                note("People are worked out when the event happens: a role or a group reaches whoever holds it then, and the responsible organization is the one that owns the case at that moment."),
                recipients));
        pages.add(page(new H3("How should they be told?"), inApp, email, escalate, escalateMinutes, escalationRecipients));
        pages.add(page(new H3("What should they read?"), contentNote, emailSection, inAppSection));
        pages.add(page(new H3("Review"), review, switchOn));

        Div body = new Div();
        pages.forEach(body::add);

        stepper.addClassName("nc-stepper");
        stepper.getElement().setAttribute("aria-label", "Steps");

        VerticalLayout layout = new VerticalLayout(stepper, body);
        layout.setPadding(false);
        add(layout);

        back.setId("nc-back");
        back.addClickListener(e -> go(step - 1));
        next.setId("nc-next");
        next.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        next.addClickListener(e -> advance());
        save.setId("nc-save-rule");
        save.addThemeVariants(ButtonVariant.LUMO_PRIMARY);
        save.addClickListener(e -> save());
        Button cancel = new Button("Cancel", e -> close());
        cancel.setId("nc-cancel");
        getFooter().add(cancel, back, next, save);

        if (existing != null) {
            load(existing);
        }

        refreshConditionFields();
        go(0);
    }

    // ------------------------------------------------------------------ fields

    private void configureFields() {
        name.setId("nc-rule-name");
        name.setWidthFull();
        name.setRequired(true);
        name.setMaxLength(100);
        description.setId("nc-rule-description");
        description.setWidthFull();
        description.setMaxLength(500);

        List<NotificationTrigger> ordered = new ArrayList<>(Arrays.asList(NotificationTrigger.values()));
        ordered.sort(Comparator.comparing((NotificationTrigger t) -> t.group().ordinal()).thenComparing(NotificationTrigger::ordinal));
        trigger.setItems(ordered);
        trigger.setItemLabelGenerator(t -> t.group().label() + ": " + t.label());
        trigger.setId("nc-rule-trigger");
        trigger.setWidthFull();
        trigger.setRequired(true);
        trigger.addValueChangeListener(e -> {
            triggerHelp.setText(e.getValue() == null ? "" : e.getValue().description());
            refreshConditionFields();
        });
        triggerHelp.addClassName("nc-note");
        triggerHelp.setId("nc-trigger-help");

        sites.setItems(directory.sites());
        sites.setId("nc-rule-sites");
        sites.setWidthFull();

        orderType.setLabel("Only for this order type");
        orderType.setItems("Any", OrderType.CD.name(), OrderType.LINKS.name());
        orderType.setItemLabelGenerator(v -> "Any".equals(v) ? "Any (CD or download links)" : OrderType.valueOf(v).label());
        orderType.setValue("Any");
        orderType.setId("nc-rule-order-type");
        orderType.setWidthFull();

        vendor.setLabel("Only for this vendor");
        vendor.setItems("Any", Vendor.IMEKA.name(), Vendor.DURAMAP.name(), Vendor.NEUROREADER.name());
        vendor.setItemLabelGenerator(v -> "Any".equals(v) ? "Any vendor" : v.charAt(0) + v.substring(1).toLowerCase());
        vendor.setValue("Any");
        vendor.setId("nc-rule-vendor");
        vendor.setWidthFull();

        approachingHours.setMin(1);
        approachingHours.setMax(29);
        approachingHours.setStepButtonsVisible(true);
        approachingHours.setId("nc-rule-hours");
        approachingHours.setHelperText("The deadline is 30 operating hours after images are received.");
        approachingHours.setWidthFull();

        inApp.setId("nc-rule-inapp");
        email.setId("nc-rule-email");
        email.addValueChangeListener(e -> refreshDelivery());
        inApp.addValueChangeListener(e -> refreshDelivery());

        template.setItems(directory.templates().stream().map(NotificationTemplateService.Row::template)
                .filter(t -> t.isActive() && t.getChannel() == TemplateChannel.EMAIL).toList());
        template.setItemLabelGenerator(NotificationTemplateEntity::getName);
        template.setId("nc-rule-template");
        template.setWidthFull();
        template.setClearButtonVisible(true);
        template.addValueChangeListener(e -> refreshContentPreview());

        emailOwn.setId("nc-rule-email-own");
        emailOwn.addValueChangeListener(e -> {
            refreshContentFields();
            refreshContentPreview();
        });
        emailSubject.setId("nc-rule-email-subject");
        emailSubject.setWidthFull();
        emailSubject.setMaxLength(TemplateRenderer.MAX_SUBJECT);
        emailSubject.setValueChangeMode(ValueChangeMode.LAZY);
        emailSubject.setHelperText("A single line. Patient information is never allowed in a subject.");
        emailSubject.addValueChangeListener(e -> refreshContentPreview());
        emailBody.setId("nc-rule-email-body");
        emailBody.setWidthFull();
        emailBody.setMinHeight("9rem");
        emailBody.setMaxLength(TemplateRenderer.MAX_BODY);
        emailBody.setValueChangeMode(ValueChangeMode.LAZY);
        emailBody.setHelperText("Plain text. Placeholders such as {{site}} are filled in when the email is sent.");
        emailBody.addValueChangeListener(e -> refreshContentPreview());
        emailPreview.setId("nc-content-email-preview");
        emailPreview.getElement().setAttribute("aria-live", "polite");

        inAppTemplate.setItems(directory.templates().stream().map(NotificationTemplateService.Row::template)
                .filter(t -> t.isActive() && t.getChannel() == TemplateChannel.IN_APP).toList());
        inAppTemplate.setItemLabelGenerator(NotificationTemplateEntity::getName);
        inAppTemplate.setId("nc-rule-inapp-template");
        inAppTemplate.setWidthFull();
        inAppTemplate.setClearButtonVisible(true);
        inAppTemplate.addValueChangeListener(e -> refreshContentPreview());

        inAppOwn.setId("nc-rule-inapp-own");
        inAppOwn.addValueChangeListener(e -> {
            refreshContentFields();
            refreshContentPreview();
        });
        inAppTitle.setId("nc-rule-inapp-title");
        inAppTitle.setWidthFull();
        inAppTitle.setMaxLength(TemplateRenderer.MAX_IN_APP_TITLE);
        inAppTitle.setValueChangeMode(ValueChangeMode.LAZY);
        inAppTitle.setHelperText("One short line. Never patient information.");
        inAppTitle.addValueChangeListener(e -> refreshContentPreview());
        inAppMessage.setId("nc-rule-inapp-message");
        inAppMessage.setWidthFull();
        inAppMessage.setMinHeight("6rem");
        inAppMessage.setMaxLength(TemplateRenderer.MAX_IN_APP_MESSAGE);
        inAppMessage.setValueChangeMode(ValueChangeMode.LAZY);
        inAppMessage.setHelperText("At most " + TemplateRenderer.MAX_IN_APP_LINES + " lines of plain text. Placeholders such as {{site}} are filled in when it is created.");
        inAppMessage.addValueChangeListener(e -> refreshContentPreview());
        inAppPreview.setId("nc-content-inapp-preview");
        inAppPreview.getElement().setAttribute("aria-live", "polite");

        contentNote.addClassName("nc-note");
        contentNote.setId("nc-content-note");
        contentNote.setText("Email and in-app notifications have their own words: changing one never changes the other. "
                + "Choose a saved template for each, or write the words for this rule only.");

        Div emailBox = new Div(new H3("Email"), template, templateHelp(), emailOwn, emailSubject, emailBody, new H3("Preview"), emailPreview);
        emailSection.add(emailBox);
        emailSection.addClassName("nc-card");
        emailSection.setId("nc-content-email");

        Div inAppBox = new Div(new H3("In-app notification"), inAppTemplate, inAppHelp(), inAppOwn, inAppTitle, inAppMessage, new H3("Preview"), inAppPreview);
        inAppSection.add(inAppBox);
        inAppSection.addClassName("nc-card");
        inAppSection.setId("nc-content-inapp");

        escalate.setId("nc-rule-escalate");
        escalate.addValueChangeListener(e -> refreshDelivery());
        escalateMinutes.setMin(5);
        escalateMinutes.setMax(10080);
        escalateMinutes.setValue(60);
        escalateMinutes.setStepButtonsVisible(true);
        escalateMinutes.setId("nc-rule-escalate-minutes");
        escalateMinutes.setHelperText("Escalation waits for someone to acknowledge it in the app.");

        switchOn.setId("nc-rule-enable");
        switchOn.addValueChangeListener(e -> save.setText(e.getValue() ? "Save and switch on" : "Save (rule stays off)"));
        review.setId("nc-review");
        review.getElement().setAttribute("aria-live", "polite");

        refreshDelivery();
    }

    private Component conditionFields() {
        Div box = new Div(sites, orderType, vendor, approachingHours);
        box.addClassName("nc-card");

        return box;
    }

    private Component templateHelp() {
        Span help = new Span("Templates are managed on the Email Templates tab. The default templates contain no patient information.");
        help.addClassName("nc-muted");

        return help;
    }

    private Component inAppHelp() {
        Span help = new Span("Without a template or words of its own, the notification keeps the text the event carries, as before.");
        help.addClassName("nc-muted");
        help.setId("nc-inapp-default-note");

        return help;
    }

    /** Each channel's section is shown only while the channel is on; the words fields only while "for this rule only" is ticked. */
    private void refreshContentFields() {
        emailSection.setVisible(email.getValue());
        emailSubject.setVisible(emailOwn.getValue());
        emailBody.setVisible(emailOwn.getValue());
        inAppSection.setVisible(inApp.getValue());
        inAppTitle.setVisible(inAppOwn.getValue());
        inAppMessage.setVisible(inAppOwn.getValue());

        if (!email.getValue() && !inApp.getValue()) {
            contentNote.setText("Choose how to deliver the notification first (the previous step): in the app, by email, or both.");
        } else {
            contentNote.setText("Email and in-app notifications have their own words: changing one never changes the other. "
                    + "Choose a saved template for each, or write the words for this rule only.");
        }
    }

    /** The live preview of both channels, from sample data. Built from text nodes, so nothing typed can inject markup. */
    private void refreshContentPreview() {
        emailPreview.removeAll();
        inAppPreview.removeAll();

        if (trigger.getValue() == null || (!email.getValue() && !inApp.getValue())) {
            return;
        }

        NotificationRuleService.ContentPreview p = service.previewContent(draft());

        if (email.getValue()) {
            Div subjectLine = new Div();
            subjectLine.addClassName("nc-preview__subject");
            subjectLine.setId("nc-content-email-subject-preview");
            subjectLine.setText("Subject: " + p.emailSubject());

            Div text = new Div();
            text.addClassName("nc-preview");
            text.setId("nc-content-email-body-preview");
            text.setText(p.emailBody());

            emailPreview.add(subjectLine, text);

            if (!p.emailProblems().isEmpty()) {
                emailPreview.add(TemplateEditorDialog.problems(p.emailProblems()));
            }
        }

        if (inApp.getValue()) {
            if (p.inAppIsDefault()) {
                Div none = new Div();
                none.addClassName("nc-note");
                none.setId("nc-inapp-preview-default");
                none.setText("No words of its own: this notification keeps the text the event carries.");
                inAppPreview.add(none);
            } else {
                NotificationSeverity severity = DefaultSeverities.of(trigger.getValue().category());
                String title = p.inAppTitle() == null ? trigger.getValue().label() : p.inAppTitle();
                String message = p.inAppMessage() == null ? "" : p.inAppMessage();

                inAppPreview.add(new InAppPreview(title, message, severity));

                if (!p.inAppProblems().isEmpty()) {
                    inAppPreview.add(TemplateEditorDialog.problems(p.inAppProblems()));
                }
            }
        }

        if (!p.blank().isEmpty()) {
            Div note = new Div();
            note.addClassName("nc-note");
            note.setText("For \"" + trigger.getValue().label() + "\" these have no value and will be left blank: " + String.join(", ", p.blank()));
            inAppPreview.add(note);
        }
    }

    private static Div note(String text) {
        Div n = new Div();
        n.addClassName("nc-note");
        n.setText(text);

        return n;
    }

    private static Div page(Component... parts) {
        Div p = new Div(parts);
        p.addClassName("nc-page");

        return p;
    }

    private void refreshConditionFields() {
        NotificationTrigger t = trigger.getValue();
        Set<RuleCondition> allowed = t == null ? Set.of() : t.conditions();

        sites.setVisible(allowed.contains(RuleCondition.SITE));
        orderType.setVisible(allowed.contains(RuleCondition.ORDER_TYPE));
        vendor.setVisible(allowed.contains(RuleCondition.VENDOR));
        approachingHours.setVisible(allowed.contains(RuleCondition.APPROACHING_HOURS));
        approachingHours.setRequiredIndicatorVisible(allowed.contains(RuleCondition.APPROACHING_HOURS));
    }

    private void refreshDelivery() {
        refreshContentFields();
        escalateMinutes.setVisible(escalate.getValue());
        escalationRecipients.setVisible(escalate.getValue());
    }

    // ------------------------------------------------------------------ steps

    private void advance() {
        if (step == 0 && name.getValue().isBlank()) {
            name.setInvalid(true);
            name.setErrorMessage("Give the rule a name.");
            name.focus();

            return;
        }

        if (step == 1 && trigger.getValue() == null) {
            trigger.setInvalid(true);
            trigger.setErrorMessage("Choose what should cause the notification.");
            trigger.focus();

            return;
        }

        go(step + 1);
    }

    private void go(int target) {
        step = Math.max(0, Math.min(STEPS.length - 1, target));

        for (int i = 0; i < pages.size(); i++) {
            pages.get(i).setVisible(i == step);
        }

        stepper.removeAll();

        for (int i = 0; i < STEPS.length; i++) {
            ListItem item = new ListItem((i + 1) + ". " + STEPS[i]);
            item.addClassName("nc-step");

            if (i == step) {
                item.addClassName("nc-step--current");
                item.getElement().setAttribute("aria-current", "step");
            } else if (i < step) {
                item.addClassName("nc-step--done");
            }

            stepper.add(item);
        }

        back.setVisible(step > 0);
        next.setVisible(step < STEPS.length - 1);
        save.setVisible(step == STEPS.length - 1);

        if (step == CONTENT_STEP) {
            refreshContentFields();
            refreshContentPreview();
        }

        if (step == STEPS.length - 1) {
            renderReview(List.of());
        }

        focusFirst();
    }

    private void focusFirst() {
        switch (step) {
            case 0 -> name.focus();
            case 1 -> trigger.focus();
            case 2 -> recipients.firstField().getElement().callJsFunction("focus");
            case 3 -> inApp.focus();
            case CONTENT_STEP -> (email.getValue() ? template : inAppTemplate).focus();
            default -> switchOn.focus();
        }
    }

    // ------------------------------------------------------------------ draft

    private Draft draft() {
        NotificationTrigger t = trigger.getValue();
        Set<RuleCondition> allowed = t == null ? Set.of() : t.conditions();
        List<String> chosenSites = allowed.contains(RuleCondition.SITE) ? new ArrayList<>(sites.getValue()) : List.of();

        return new Draft(
                ruleId,
                name.getValue(),
                description.getValue(),
                t,
                switchOn.getValue(),
                chosenSites,
                allowed.contains(RuleCondition.ORDER_TYPE) && !"Any".equals(orderType.getValue()) ? orderType.getValue() : null,
                allowed.contains(RuleCondition.VENDOR) && !"Any".equals(vendor.getValue()) ? vendor.getValue() : null,
                allowed.contains(RuleCondition.APPROACHING_HOURS) ? approachingHours.getValue() : null,
                inApp.getValue(),
                email.getValue(),
                email.getValue() && template.getValue() != null ? template.getValue().getId() : null,
                recipients.getValue(),
                escalate.getValue() ? escalateMinutes.getValue() : null,
                escalate.getValue() ? escalationRecipients.getValue() : List.of(),
                expectedVersion,
                inApp.getValue() && inAppTemplate.getValue() != null ? inAppTemplate.getValue().getId() : null,
                email.getValue() && emailOwn.getValue() ? emailSubject.getValue() : null,
                email.getValue() && emailOwn.getValue() ? emailBody.getValue() : null,
                inApp.getValue() && inAppOwn.getValue() ? inAppTitle.getValue() : null,
                inApp.getValue() && inAppOwn.getValue() ? inAppMessage.getValue() : null);
    }

    private void load(Draft d) {
        name.setValue(d.name());
        description.setValue(d.description() == null ? "" : d.description());
        trigger.setValue(d.trigger());
        sites.setValue(new java.util.LinkedHashSet<>(d.sites()));
        orderType.setValue(d.orderType() == null ? "Any" : d.orderType());
        vendor.setValue(d.vendor() == null ? "Any" : d.vendor());
        approachingHours.setValue(d.approachingHours());
        inApp.setValue(d.inApp());
        email.setValue(d.email());
        template.setValue(directory.templates().stream().map(NotificationTemplateService.Row::template)
                .filter(t -> t.getId().equals(d.templateId())).findFirst().orElse(null));
        inAppTemplate.setValue(directory.templates().stream().map(NotificationTemplateService.Row::template)
                .filter(t -> t.getId().equals(d.inAppTemplateId())).findFirst().orElse(null));
        emailOwn.setValue(d.emailSubjectOverride() != null || d.emailBodyOverride() != null);
        emailSubject.setValue(d.emailSubjectOverride() == null ? "" : d.emailSubjectOverride());
        emailBody.setValue(d.emailBodyOverride() == null ? "" : d.emailBodyOverride());
        inAppOwn.setValue(d.inAppTitleOverride() != null || d.inAppMessageOverride() != null);
        inAppTitle.setValue(d.inAppTitleOverride() == null ? "" : d.inAppTitleOverride());
        inAppMessage.setValue(d.inAppMessageOverride() == null ? "" : d.inAppMessageOverride());
        recipients.setValue(d.recipients());
        escalate.setValue(d.escalateAfterMinutes() != null);
        escalateMinutes.setValue(d.escalateAfterMinutes() == null ? 60 : d.escalateAfterMinutes());
        escalationRecipients.setValue(d.escalationRecipients());
        switchOn.setValue(d.enabled());
        refreshDelivery();
    }

    // ------------------------------------------------------------------ review and save

    private void renderReview(List<String> saveProblems) {
        review.removeAll();
        Draft d = draft();

        Preview preview = service.preview(d);
        List<String> problems = new ArrayList<>(service.validate(d, true));
        problems.addAll(saveProblems.stream().filter(p -> !problems.contains(p)).toList());

        review.add(note(sentence(d)));

        if ((d.email() || d.inApp()) && d.trigger() != null) {
            review.add(contentReview(d));
        }

        if (!preview.lines().isEmpty()) {
            Div who = new Div();
            who.addClassName("nc-card");
            who.setId("nc-review-who");
            who.add(new H3("Who would be told"));
            who.add(new Span("Today this reaches " + preview.people() + " signed-in " + (preview.people() == 1 ? "person" : "people")
                    + (preview.outside() > 0 ? " and " + preview.outside() + " outside address" + (preview.outside() == 1 ? "" : "es") : "") + "."));

            preview.lines().forEach(l -> {
                Div line = new Div();
                line.setText((l.problem() ? "⚠ " : "") + l.text() + (l.people().isEmpty() ? "" : ": " + String.join(", ", l.people())));
                who.add(line);
            });

            review.add(who);
        }

        if (problems.isEmpty()) {
            Div ok = new Div();
            ok.addClassName("nc-ok");
            ok.setText("Everything is in order. You can switch this rule on.");
            review.add(ok);
        } else {
            review.add(TemplateEditorDialog.problems(problems));
        }

        save.setText(switchOn.getValue() ? "Save and switch on" : "Save (rule stays off)");
    }

    /** What each channel will say, from sample data: the same previews as the Content step, so the last look is of the actual words. */
    private Div contentReview(Draft d) {
        NotificationRuleService.ContentPreview p = service.previewContent(d);
        Div card = new Div();
        card.addClassName("nc-card");
        card.setId("nc-review-content");
        card.add(new H3("What they will read"));

        if (d.email()) {
            Div line = new Div();
            line.setId("nc-review-email");
            line.setText("Email \u2014 " + p.emailSubject());
            card.add(line);
        }

        if (d.inApp()) {
            Div line = new Div();
            line.setId("nc-review-inapp");
            line.setText(p.inAppIsDefault() ? "In the app \u2014 the text the event carries"
                    : "In the app \u2014 " + (p.inAppTitle() == null ? trigger.getValue().label() : p.inAppTitle())
                            + (p.inAppMessage() == null ? "" : ": " + p.inAppMessage()));
            card.add(line);
        }

        return card;
    }

    private String sentence(Draft d) {
        StringBuilder s = new StringBuilder("When ");
        s.append(d.trigger() == null ? "(choose an event)" : "\"" + d.trigger().label() + "\"");

        if (d.sites() != null && !d.sites().isEmpty()) {
            s.append(" at ").append(String.join(", ", d.sites()));
        }

        if (d.orderType() != null) {
            s.append(" for ").append(OrderType.valueOf(d.orderType()).label());
        }

        if (d.vendor() != null) {
            s.append(" by ").append(d.vendor().charAt(0)).append(d.vendor().substring(1).toLowerCase());
        }

        if (d.approachingHours() != null) {
            s.append(", ").append(d.approachingHours()).append(" operating hours before the deadline");
        }

        s.append(", tell ").append(directory.summarize(d.recipients(), 4));
        s.append(d.inApp() && d.email() ? " in the app and by email" : d.email() ? " by email" : d.inApp() ? " in the app" : " (no way to deliver chosen)");

        if (d.escalateAfterMinutes() != null) {
            s.append(". If nobody acknowledges it within ").append(d.escalateAfterMinutes()).append(" minutes, also tell ")
                    .append(directory.summarize(d.escalationRecipients(), 3));
        }

        return s.append(".").toString();
    }

    private void save() {
        try {
            service.save(draft());
            UiFormat.success(switchOn.getValue() ? "Rule saved and switched on." : (wasEnabled ? "Rule saved and switched off." : "Rule saved. It is off until you switch it on."));
            close();
            onSaved.run();
        } catch (AutomationValidationException ex) {
            renderReview(ex.problems());
        } catch (org.springframework.dao.OptimisticLockingFailureException ex) {
            UiFormat.error("Someone else changed this rule while you were editing. Close this window and open the rule again.");
        }
    }
}
