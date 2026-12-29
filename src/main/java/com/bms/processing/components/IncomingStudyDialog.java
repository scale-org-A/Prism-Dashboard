package com.bms.processing.components;

import com.bms.processing.components.ui.Badges;
import com.bms.processing.components.ui.Badges.Tone;
import com.bms.processing.components.ui.UiFormat;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.discovery.IncomingStudyService;
import com.bms.processing.service.discovery.IntakeStates;
import com.bms.processing.service.protocol.ProtocolValidationService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.combobox.ComboBox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H4;
import com.vaadin.flow.component.html.Span;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextArea;
import org.springframework.security.access.AccessDeniedException;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Review of one incoming study: what the archive reported, how complete it looks, why it was (not) matched, and the
 * staff decisions. All decisions go through {@link IncomingStudyService}; this class only gathers input.
 */
public class IncomingStudyDialog extends Dialog {

    private final IncomingStudyService service;
    private final CurrentUserService currentUser;
    private final Runnable onChange;
    private final Consumer<CaseRecordEntity> openCase;
    private final DiscoveredStudyEntity study;

    private final ComboBox<CaseRecordEntity> caseBox = new ComboBox<>("Case this study belongs to");
    private final TextArea note = new TextArea("Note");
    private final Checkbox replaceLink = new Checkbox("Replace the case's existing study link");
    private final TextArea unsettledReason = new TextArea("Why confirm completeness although the archive has not shown the study to be complete?");
    private final Div comparison = new Div();

    // 10162026 Phase 2.1: what staff verify before the images can be marked received
    private final Checkbox verifyIdentity = new Checkbox("The patient in the study is the patient of this case (name, date of birth and ID)");
    private final Checkbox verifyAssociation = new Checkbox("This is the study that was ordered for this case (date, description, accession)");
    private final Checkbox verifyCompleteness = new Checkbox("All images of the study have arrived");

    public IncomingStudyDialog(
            DiscoveredStudyEntity study,
            IncomingStudyService service,
            ProtocolValidationService protocol,
            CaseRecordService caseRecordService,
            CurrentUserService currentUser,
            Runnable onChange,
            Consumer<CaseRecordEntity> openCase
    ) {
        this.study = study;
        this.service = service;
        this.currentUser = currentUser;
        this.onChange = onChange;
        this.openCase = openCase;

        setHeaderTitle("Incoming study");
        setWidth("860px");
        setMaxWidth("96vw");

        List<CaseRecordEntity> cases = caseRecordService.findAll().stream()
                .filter(c -> c.getPatientStatus() != PatientStatus.CANCELLED)
                .sorted(Comparator.comparing((CaseRecordEntity c) -> c.getPatientLastName() == null ? "" : c.getPatientLastName().toLowerCase()))
                .toList();

        caseBox.setItems((item, filter) -> label(item).toLowerCase().contains(filter.toLowerCase()), cases);
        caseBox.setItemLabelGenerator(IncomingStudyDialog::label);
        caseBox.setWidthFull();
        caseBox.setClearButtonVisible(true);
        caseBox.setHelperText("Type a last name, patient ID or status to search.");

        if (study.getMatchCaseId() != null) {
            cases.stream().filter(c -> Objects.equals(c.getId(), study.getMatchCaseId())).findFirst().ifPresent(caseBox::setValue);
        }

        caseBox.addValueChangeListener(event -> renderComparison(event.getValue()));

        note.setWidthFull();
        note.setMinHeight("70px");
        note.setMaxLength(2000);
        note.setHelperText("Required when conflicts or possible duplicates were reported.");

        unsettledReason.setWidthFull();
        unsettledReason.setMinHeight("60px");
        unsettledReason.setMaxLength(1000);
        unsettledReason.setVisible(!study.getCompleteness().isSettled());

        replaceLink.setVisible(false);

        VerticalLayout content = new VerticalLayout();
        content.setPadding(false);
        content.setSpacing(true);

        content.add(
                section("Study", studyDetails()));
        arrivalSection().ifPresent(content::add);
        content.add(
                section("Completeness", completeness()),
                section("Protocol check", new ProtocolPanel(study, protocol, currentUser, onChange)),
                section("Match", matchDetails()),
                caseBox,
                comparison
        );

        content.add(section("Verification", verificationDetails()));

        if (currentUser.canEdit() && study.getReviewStatus() != StudyReviewStatus.DISMISSED) {
            verifyIdentity.setId("verify-identity");
            verifyAssociation.setId("verify-association");
            verifyCompleteness.setId("verify-completeness");
            verifyIdentity.setValue(study.isIdentityVerified());
            verifyAssociation.setValue(study.isAssociationVerified());
            verifyCompleteness.setValue(study.isCompletenessVerified());

            Div checks = new Div(verifyIdentity, verifyAssociation, verifyCompleteness);
            checks.getStyle().set("display", "flex").set("flex-direction", "column").set("gap", "0.25rem");
            content.add(checks, note, replaceLink, unsettledReason);
        }

        add(content);
        getFooter().add(buttons());

        renderComparison(caseBox.getValue());
    }

    // ------------------------------------------------------------------ sections

    private Div studyDetails() {
        Div box = new Div();

        box.add(row("Study date", UiFormat.date(study.getStudyDate()) + (study.getStudyTime() == null ? "" : "  " + study.getStudyTime())));
        box.add(row("Description", UiFormat.orDash(study.getStudyDescription())));
        box.add(row("Modalities", UiFormat.orDash(study.getModalities())));
        box.add(row("Series / instances", (study.getSeriesCount() == null ? "?" : study.getSeriesCount())
                + " / " + (study.getInstanceCount() == null ? "not reported" : study.getInstanceCount())));
        box.add(row("Patient", UiFormat.orDash(study.getPatientName())));
        box.add(row("Patient ID", UiFormat.orDash(study.getPatientId())));
        box.add(row("Birth date / sex", UiFormat.date(study.getPatientBirthDate()) + " / " + UiFormat.orDash(study.getPatientSex())));
        box.add(row("Accession", UiFormat.orDash(study.getAccessionNumber())));
        box.add(row("First / last seen", UiFormat.dateTime(study.getFirstSeenAt()) + " / " + UiFormat.dateTime(study.getLastSeenAt())));

        return box;
    }

    private Div completeness() {
        Div box = new Div();

        box.add(completenessBadge(study.getCompleteness()));

        Span basis = new Span(" " + UiFormat.orDash(study.getCompletenessBasis()));
        basis.getStyle().set("color", "var(--lumo-secondary-text-color)");
        box.add(basis);

        if (study.getCompleteness() == StudyCompleteness.UNVERIFIED || study.getCompleteness() == StudyCompleteness.STABILIZING) {
            Div caution = new Div(new Span(
                    "Prism cannot know from the archive that every image has arrived. "
                            + "Staff may state that the study is complete."));
            caution.getStyle().set("font-size", "var(--lumo-font-size-s)").set("color", "var(--lumo-secondary-text-color)")
                    .set("margin-top", "0.4rem");
            box.add(caution);
        }

        return box;
    }

    /** What has been verified so far. A study existing in the archive is not verification; only a person's confirmation is. */
    private Div verificationDetails() {
        Div box = new Div();
        box.setId("verification-status");

        box.add(check("Patient", study.isIdentityVerified()), check("Study", study.isAssociationVerified()),
                check("Images complete", study.isCompletenessVerified()));

        if (study.getVerifiedBy() != null) {
            Div who = new Div(new Span("Verified by " + study.getVerifiedBy() + " on " + UiFormat.dateTime(study.getVerifiedAt())));
            who.getStyle().set("color", "var(--lumo-secondary-text-color)").set("margin-top", "0.35rem");
            box.add(who);
        }

        if (study.getVerificationNote() != null) {
            Div why = new Div(new Span("Completeness accepted although the archive had not shown it settled: " + study.getVerificationNote()));
            why.getStyle().set("color", "var(--lumo-secondary-text-color)");
            box.add(why);
        }

        if (study.getCreatedCaseId() != null) {
            Div made = new Div(new Span("The case was created from this study by "
                    + ("SYSTEM".equals(study.getCaseCreatedBy()) ? "the system" : study.getCaseCreatedBy()) + "."));
            made.getStyle().set("color", "var(--lumo-secondary-text-color)");
            box.add(made);
        }

        return box;
    }

    private static Span check(String what, boolean done) {
        Span chip = Badges.of(what + (done ? ": verified" : ": not verified"), done ? Tone.SUCCESS : Tone.WARNING);
        chip.getStyle().set("margin-right", "0.35rem");

        return chip;
    }

    private Div matchDetails() {
        Div box = new Div();

        box.add(statusBadge(study.getReviewStatus()));

        if (study.getMatchConfidence() != null) {
            box.add(new Span("  confidence " + study.getMatchConfidence() + "/100"));
        }

        if (study.isPossibleDuplicate()) {
            box.add(Badges.of("Possible duplicate", Tone.WARNING));
        }

        if (study.isDemographicMismatch()) {
            box.add(Badges.of("Demographics differ", Tone.ERROR));
        }

        if (study.isIdentifierConflict()) {
            box.add(Badges.of("Identifier conflict", Tone.ERROR));
        }

        if (study.getMatchEvidence() != null && !study.getMatchEvidence().isBlank()) {
            Div evidence = new Div();
            evidence.getStyle().set("margin-top", "0.5rem").set("font-size", "var(--lumo-font-size-s)");

            for (String line : study.getMatchEvidence().split("\n")) {
                Div item = new Div(new Span("• " + line));
                evidence.add(item);
            }

            box.add(evidence);
        }

        if (study.getReviewedBy() != null) {
            Div reviewed = new Div(new Span("Reviewed by " + study.getReviewedBy() + " on " + UiFormat.dateTime(study.getReviewedAt())
                    + (study.getReviewNote() == null ? "" : ": " + study.getReviewNote())));
            reviewed.getStyle().set("margin-top", "0.5rem").set("color", "var(--lumo-secondary-text-color)");
            box.add(reviewed);
        }

        return box;
    }

    private void renderComparison(CaseRecordEntity selected) {
        comparison.removeAll();
        replaceLink.setVisible(false);

        if (selected == null) {
            return;
        }

        Div table = new Div();
        table.getStyle().set("display", "grid").set("grid-template-columns", "10rem 1fr 1fr 4rem").set("gap", "0.25rem 0.75rem")
                .set("font-size", "var(--lumo-font-size-s)");

        table.add(head("Field"), head("Incoming study"), head("Selected case"), head(""));

        compare(table, "Patient ID", study.getPatientId(), selected.getPatientId());
        compare(table, "Name", dicomName(study.getPatientName()), join(selected.getPatientLastName(), selected.getPatientFirstName()));
        compare(table, "Birth date", UiFormat.date(study.getPatientBirthDate()), UiFormat.date(selected.getDateOfBirth()));
        compare(table, "Sex", study.getPatientSex(), selected.getSex());
        compare(table, "Accession", study.getAccessionNumber(), selected.getAccessionNumber());
        compare(table, "Study / scan date", UiFormat.date(study.getStudyDate()), UiFormat.date(selected.getDateScanned()));

        table.add(new Span("Case status"), new Span(""), new Span(String.valueOf(selected.getPatientStatus())), new Span(""));

        String existing = selected.getStudyInstanceUid();
        boolean linkedElsewhere = existing != null && !existing.isBlank() && !existing.equals(study.getStudyInstanceUid());

        replaceLink.setVisible(linkedElsewhere);
        replaceLink.setValue(false);

        comparison.add(table);

        if (linkedElsewhere) {
            Div warn = new Div(new Span("This case is already linked to a different study."));
            warn.getStyle().set("color", "var(--lumo-error-text-color)").set("margin-top", "0.4rem");
            comparison.add(warn);
        }
    }

    private void compare(Div table, String field, String fromStudy, String fromCase) {
        boolean bothPresent = fromStudy != null && !fromStudy.isBlank() && fromCase != null && !fromCase.isBlank();
        boolean same = bothPresent && fromStudy.trim().equalsIgnoreCase(fromCase.trim());

        Span mark = new Span(!bothPresent ? "n/a" : same ? "match" : "differs");

        if (bothPresent) {
            mark.getStyle().set("color", same ? "var(--lumo-success-text-color)" : "var(--lumo-error-text-color)")
                    .set("font-weight", "600");
        }

        table.add(new Span(field), new Span(UiFormat.orDash(fromStudy)), new Span(UiFormat.orDash(fromCase)), mark);
    }

    // ------------------------------------------------------------------ actions

    private HorizontalLayout buttons() {
        Button close = new Button("Close", event -> close());
        HorizontalLayout layout = new HorizontalLayout();

        Button open = new Button("Open case", event -> {
            if (caseBox.getValue() != null) {
                openCase.accept(caseBox.getValue());
            }
        });
        open.addThemeVariants(ButtonVariant.LUMO_TERTIARY);
        layout.add(open);

        if (currentUser.canEdit()) {
            if (study.getReviewStatus() == StudyReviewStatus.DISMISSED) {
                layout.add(button("Reopen", ButtonVariant.LUMO_PRIMARY, () -> run(() -> service.reopen(study.getId()), "Study reopened.")));
            } else {
                layout.add(
                        button("Dismiss…", ButtonVariant.LUMO_ERROR, () -> prompt("Dismiss study", "Reason (this only takes the study out of intake: nothing is deleted or changed in the archive)",
                                reason -> run(() -> service.dismiss(study.getId(), reason), "Study dismissed."))),
                        button("Re-match", ButtonVariant.LUMO_TERTIARY, () -> run(() -> service.rematch(study.getId()), "Matching repeated.")),
                        button("State complete…", ButtonVariant.LUMO_TERTIARY, () -> prompt("State that the study is complete",
                                "Reason (for example: the site confirmed all series were sent)",
                                reason -> run(() -> service.attestComplete(study.getId(), reason), "Recorded."))),
                        button("Mark incomplete…", ButtonVariant.LUMO_TERTIARY, () -> prompt("Mark the study incomplete",
                                "What is missing?",
                                reason -> run(() -> service.markIncomplete(study.getId(), reason), "Marked incomplete."))),
                        button("Confirm association", ButtonVariant.LUMO_PRIMARY, () -> withCase(
                                c -> run(() -> service.confirmAssociation(study.getId(), c.getId(), note.getValue(), replaceLink.getValue(),
                                                verification(), unsettledReason.getValue()),
                                        "Study verified and linked to the case."))),
                        button("Confirm and mark acquired", ButtonVariant.LUMO_SUCCESS, () -> withCase(
                                c -> run(() -> service.confirmAndMarkAcquired(study.getId(), c.getId(), note.getValue(),
                                                replaceLink.getValue(), unsettledReason.getValue(), verification()),
                                        "Study verified and linked, and the case marked acquired.")))
                );

                if (study.getReviewStatus() == StudyReviewStatus.CONFIRMED && !study.isCompletenessVerified()) {
                    layout.add(button("Confirm completeness", ButtonVariant.LUMO_PRIMARY, () -> run(
                            () -> service.confirmCompleteness(study.getId(), unsettledReason.getValue()), "Completeness verified.")));
                }

                if (study.getCreatedCaseId() == null && study.getMatchCaseId() == null
                        && study.getReviewStatus() != StudyReviewStatus.CONFIRMED) {
                    layout.add(button("Create case from study", ButtonVariant.LUMO_TERTIARY, () -> run(
                            () -> service.createCaseFromStudy(study.getId()), "Upcoming case created from the study.")));
                }
            }
        }

        layout.add(close);
        layout.setSpacing(true);
        // 10202026: seven or more actions do not fit one line of an 860 px dialog; they wrap instead of being clipped (Dismiss was out of reach)
        layout.getStyle().set("flex-wrap", "wrap").set("justify-content", "flex-end");

        return layout;
    }

    private IntakeStates.Verification verification() {
        return new IntakeStates.Verification(verifyIdentity.getValue(), verifyAssociation.getValue(), verifyCompleteness.getValue());
    }

    private void withCase(Consumer<CaseRecordEntity> action) {
        if (caseBox.getValue() == null) {
            UiFormat.error("Choose the case this study belongs to.");
            return;
        }

        action.accept(caseBox.getValue());
    }

    private void run(Runnable action, String successMessage) {
        try {
            action.run();
            UiFormat.success(successMessage);
            onChange.run();
            close();
        } catch (InvalidWorkflowTransitionException | IllegalArgumentException ex) {
            UiFormat.error(ex.getMessage());
        } catch (AccessDeniedException ex) {
            UiFormat.error("You are not authorized to do that.");
        }
    }

    /** 10202026 How the study reached Prism through the BMS_CACHE relay, when it did. Counts as the sender reported them, never a verdict on completeness. */
    private java.util.Optional<Div> arrivalSection() {
        return service.arrivalOf(study.getId()).map(a -> {
            Div box = new Div();
            box.setId("relay-arrival");
            box.add(row("Reported by", "BMS_CACHE relay" + (a.sourceAe() == null ? "" : " (from " + a.sourceAe() + ")")));
            box.add(row("First / last report", UiFormat.dateTime(a.firstReport()) + " / " + UiFormat.dateTime(a.lastReport())));
            box.add(row("Series seen", a.series() + " (" + a.images() + " images reported)"));
            box.add(row("State", a.settled() ? "Settled: no report for the settling window (this does not mean every image arrived)" : "Still arriving"));
            box.add(row("Metadata lookup", "DONE".equals(a.lookup()) ? "Done" : "FAILED".equals(a.lookup()) ? "Failed after every attempt" : "Waiting or retrying"
                    + (a.lookupProblem() == null ? "" : " (" + a.lookupProblem() + ")")));

            if (a.reports() > 1) {
                Span more = new Span("More series arrived after the first report. Check that the study is still complete before relying on an earlier verification.");
                more.addClassName("prism-muted");
                box.add(more);
            }

            return section("Arrival", box);
        });
    }

    private void prompt(String title, String label, Consumer<String> action) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(title);
        dialog.setWidth("480px");

        TextArea reason = new TextArea(label);
        reason.setWidthFull();
        reason.setMinHeight("100px");
        reason.setMaxLength(1000);

        Button cancel = new Button("Cancel", event -> dialog.close());
        Button confirm = new Button("Confirm", event -> {
            dialog.close();
            action.accept(reason.getValue());
        });
        confirm.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        dialog.add(reason);
        dialog.getFooter().add(cancel, confirm);
        dialog.open();
    }

    // ------------------------------------------------------------------ small helpers

    public static Span completenessBadge(StudyCompleteness completeness) {
        return switch (completeness) {
            case UNVERIFIED -> Badges.of("Unverified", Tone.NEUTRAL, "The archive did not report instance counts; completeness cannot be judged.");
            case STABILIZING -> Badges.of("Stabilizing", Tone.WARNING, "Images may still be arriving.");
            case STABLE -> Badges.of("Stable", Tone.INFO, "The count stopped changing. This is evidence, not proof, that all images arrived.");
            case INCOMPLETE -> Badges.of("Incomplete", Tone.ERROR, "Images appear to be missing or the transfer never settled.");
            case ATTESTED -> Badges.of("Stated complete", Tone.SUCCESS, "A person stated that every image has arrived.");
        };
    }

    public static Span statusBadge(StudyReviewStatus status) {
        return switch (status) {
            case DISCOVERED -> Badges.of("New", Tone.NEUTRAL);
            case MATCHED -> Badges.of("Matched", Tone.SUCCESS, "One case fits. A person still has to confirm.");
            case UNMATCHED -> Badges.of("Unmatched", Tone.WARNING);
            case REVIEW_REQUIRED -> Badges.of("Needs review", Tone.ERROR);
            case CONFIRMED -> Badges.of("Confirmed", Tone.SUCCESS);
            case DISMISSED -> Badges.of("Dismissed", Tone.NEUTRAL);
        };
    }

    private static String label(CaseRecordEntity c) {
        return join(c.getPatientLastName(), c.getPatientFirstName()) + " – " + UiFormat.orDash(c.getPatientId())
                + " – " + c.getPatientStatus();
    }

    private static String join(String last, String first) {
        return (last == null ? "" : last) + (first == null || first.isBlank() ? "" : ", " + first);
    }

    private static String dicomName(String dicomName) {
        return dicomName == null ? null : dicomName.replace("^", ", ").replaceAll(", +$", "");
    }

    private static Div section(String title, Div body) {
        Div section = new Div();
        H4 heading = new H4(title);
        heading.getStyle().set("margin", "0 0 0.35rem 0");
        section.add(heading, body);
        return section;
    }

    private static Div row(String label, String value) {
        Div row = new Div();
        row.getStyle().set("display", "grid").set("grid-template-columns", "10rem 1fr").set("gap", "0.5rem");
        Span l = new Span(label);
        l.getStyle().set("color", "var(--lumo-secondary-text-color)");
        row.add(l, new Span(value));
        return row;
    }

    private static Span head(String text) {
        Span span = new Span(text);
        span.getStyle().set("font-weight", "600").set("color", "var(--lumo-secondary-text-color)");
        return span;
    }

    private static Button button(String text, ButtonVariant variant, Runnable action) {
        Button button = new Button(text, event -> action.run());
        button.addThemeVariants(variant);
        return button;
    }
}
