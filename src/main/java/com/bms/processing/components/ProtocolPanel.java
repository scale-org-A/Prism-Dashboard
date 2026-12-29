package com.bms.processing.components;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.StudySeriesEntity;
import com.bms.processing.model.RequirementSeverity;
import com.bms.processing.model.ValidationResult;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.protocol.ProtocolEvaluator.RequirementFinding;
import com.bms.processing.service.protocol.ProtocolValidationService;
import com.bms.processing.service.protocol.ProtocolValidationService.Outcome;
import com.bms.processing.service.protocol.ProtocolValidationService.View;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.details.Details;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.textfield.TextArea;
import org.springframework.security.access.AccessDeniedException;

import java.time.Instant;
import java.util.List;

/**
 * The protocol check of one study: what the rule asked for, what the archive reported, and how sure the result is. It
 * always says what a result rests on (names or acquisition attributes) and that nothing here inspects images or
 * acquisition parameters, so a green result is never read as "the protocol was followed". All actions go through
 * {@link ProtocolValidationService}, which checks permissions.
 */
public class ProtocolPanel extends Div {

    private final DiscoveredStudyEntity study;
    private final ProtocolValidationService service;
    private final CurrentUserService currentUser;
    private final Runnable onChange;

    public ProtocolPanel(DiscoveredStudyEntity study, ProtocolValidationService service, CurrentUserService currentUser, Runnable onChange) {
        this.study = study;
        this.service = service;
        this.currentUser = currentUser;
        this.onChange = onChange;

        setId("protocol-panel");
        render();
    }

    private void render() {
        removeAll();

        List<View> results = service.resultsForStudy(study.getId());

        if (results.isEmpty()) {
            Span none = new Span(study.getCompleteness() != null && study.getCompleteness().isSettled()
                    ? "No protocol result yet. It is checked automatically when a rule applies, or use Check now."
                    : "Checked once the study has settled or someone states that it is complete.");
            none.getStyle().set("color", "var(--lumo-secondary-text-color)");
            add(none, actions(null));

            return;
        }

        for (View view : results) {
            add(result(view));
        }

        add(actions(results.get(0)));
        add(series());
    }

    private Div result(View view) {
        Div box = new Div();
        box.addClassName("protocol-result");
        box.getStyle().set("margin-bottom", "0.5rem");

        Div head = new Div(resultBadge(view.validation().getResult()));
        head.getStyle().set("display", "flex").set("gap", "0.5rem").set("align-items", "center").set("flex-wrap", "wrap");

        if (view.accepted()) {
            head.add(Badges.of("Accepted by " + view.validation().getOverrideBy(), Tone.INFO,
                    "Reason: " + view.validation().getOverrideReason()));
        }

        Span rule = new Span("Rule: " + view.validation().getRuleName() + " (version " + view.validation().getRuleVersion() + ") · "
                + view.validation().getSeriesCount() + " series reported · checked "
                + UiFormat.ago(view.validation().getEvaluatedAt(), Instant.now()));
        rule.getStyle().set("color", "var(--lumo-secondary-text-color)");
        head.add(rule);
        box.add(head);

        Span basis = new Span("Basis: " + view.validation().getEvidence().label() + ". This compares series names and attributes the archive reported "
                + "with the rule; it does not check images or acquisition parameters.");
        basis.setId("protocol-basis");
        basis.getStyle().set("display", "block").set("font-size", "var(--lumo-font-size-s)").set("color", "var(--lumo-secondary-text-color)")
                .set("margin", "0.25rem 0");
        box.add(basis);

        for (RequirementFinding f : view.detail().requirements()) {
            box.add(requirement(f));
        }

        for (String unexpected : view.detail().unexpectedSeries()) {
            box.add(line("Unexpected series", unexpected, Badges.of("Warning", Tone.WARNING)));
        }

        for (String note : view.detail().notes()) {
            Span n = new Span(note);
            n.getStyle().set("display", "block").set("font-size", "var(--lumo-font-size-s)");
            box.add(n);
        }

        return box;
    }

    private Div requirement(RequirementFinding f) {
        Span status = switch (f.status()) {
            case MET -> Badges.of("Detected", Tone.SUCCESS);
            case NOT_MET -> f.severity() == RequirementSeverity.BLOCKING ? Badges.of("Not found", Tone.ERROR) : Badges.of("Not found", Tone.WARNING);
            case INDETERMINATE -> Badges.of("Cannot tell", Tone.NEUTRAL, f.note());
        };

        String detail = f.attribute().label() + " like \"" + f.pattern() + "\" · found " + f.matched()
                + (f.matchedSeries().isEmpty() ? "" : " (" + String.join(", ", f.matchedSeries()) + ")")
                + (f.severity() == RequirementSeverity.ADVISORY ? " · advisory" : "")
                + (f.note() == null ? "" : " · " + f.note());

        return line(f.name(), detail, status);
    }

    private static Div line(String name, String detail, Span badge) {
        Div row = new Div();
        row.getStyle().set("display", "grid").set("grid-template-columns", "10rem 7rem 1fr").set("gap", "0.5rem").set("align-items", "start")
                .set("padding", "0.15rem 0");
        Span n = new Span(name);
        n.getStyle().set("font-weight", "600");
        Span d = new Span(detail);
        d.getStyle().set("font-size", "var(--lumo-font-size-s)");
        row.add(n, badge, d);

        return row;
    }

    private Details series() {
        List<StudySeriesEntity> all = service.seriesForStudy(study.getId());
        Div list = new Div();

        for (StudySeriesEntity s : all) {
            Span line = new Span((s.getSeriesNumber() == null ? "" : "#" + s.getSeriesNumber() + " ")
                    + UiFormat.orDash(s.getSeriesDescription())
                    + " · " + UiFormat.orDash(s.getModality())
                    + (s.getInstanceCount() == null ? "" : " · " + s.getInstanceCount() + " images"));
            line.getStyle().set("display", "block").set("font-size", "var(--lumo-font-size-s)");
            list.add(line);
        }

        Details details = new Details("Series the archive reported (" + all.size() + ")", list);
        details.setId("protocol-series");

        return details;
    }

    private HorizontalLayout actions(View first) {
        HorizontalLayout row = new HorizontalLayout();
        row.setSpacing(true);

        if (!currentUser.canEdit()) {
            return row;
        }

        Button check = new Button("Check now", e -> checkNow());
        check.setId("protocol-check-now");
        check.addThemeVariants(ButtonVariant.LUMO_SMALL);
        row.add(check);

        if (first != null && first.validation().getResult() != ValidationResult.PASS) {
            if (first.accepted()) {
                Button remove = new Button("Remove acceptance", e -> guarded(() -> {
                    service.clearOverride(first.validation().getId());
                    UiFormat.success("Acceptance removed.");
                }));
                remove.setId("protocol-clear-override");
                remove.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
                row.add(remove);
            } else {
                Button accept = new Button("Accept anyway…", e -> promptReason(first));
                accept.setId("protocol-accept");
                accept.addThemeVariants(ButtonVariant.LUMO_SMALL, ButtonVariant.LUMO_TERTIARY);
                row.add(accept);
            }
        }

        return row;
    }

    private void checkNow() {
        try {
            Outcome outcome = service.validateNow(study.getId());

            if (outcome.status() == ProtocolValidationService.OutcomeStatus.VALIDATED) {
                UiFormat.success("Protocol check done.");
            } else {
                UiFormat.error(outcome.message());
            }

            render();
            onChange.run();
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not authorized to do that.");
        }
    }

    private void promptReason(View view) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle("Accept the study despite the result");
        dialog.setWidth("520px");

        Span note = new Span("Result: " + view.validation().getResult().label() + ". The reason is kept in the audit log and is shown next to the result. "
                + "If the archive later reports different series, the acceptance no longer applies.");
        note.getStyle().set("color", "var(--lumo-secondary-text-color)");

        TextArea reason = new TextArea("Why is this study acceptable?");
        reason.setId("protocol-reason");
        reason.setWidthFull();
        reason.setMinHeight("100px");
        reason.setMaxLength(1000);

        Button confirm = new Button("Accept", e -> guarded(() -> {
            service.override(view.validation().getId(), reason.getValue());
            dialog.close();
            UiFormat.success("Study accepted.");
        }));
        confirm.setId("protocol-accept-confirm");
        confirm.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(new Div(note), reason);
        dialog.getFooter().add(new Button("Cancel", e -> dialog.close()), confirm);
        dialog.open();
    }

    private void guarded(Runnable action) {
        try {
            action.run();
            render();
            onChange.run();
        } catch (IllegalArgumentException ex) {
            UiFormat.error(ex.getMessage());
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not authorized to do that.");
        }
    }

    public static Span resultBadge(ValidationResult result) {
        return switch (result) {
            case PASS -> Badges.of(result.label(), Tone.SUCCESS, "Detected by the rule's patterns; not a check of acquisition parameters.");
            case WARNING -> Badges.of(result.label(), Tone.WARNING);
            case FAIL -> Badges.of(result.label(), Tone.ERROR);
            case UNKNOWN -> Badges.of(result.label(), Tone.NEUTRAL, "The data needed to decide is missing.");
        };
    }
}
