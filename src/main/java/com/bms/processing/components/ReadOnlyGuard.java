package com.bms.processing.components;

import com.bms.processing.service.CurrentUserService;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.HasValue;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.upload.Upload;

import java.util.Set;

/**
 * Makes a screen honest for someone who can read but not change patient work (a VIEWER, or an account with only an
 * organization): controls that would change something are disabled instead of being offered and then refused.
 *
 * This is a courtesy to the person, not security: every change is still checked by the service that performs it, so a
 * control missed here is refused there. It fails closed: in a dialog every button is disabled unless it is one of the
 * few that only look or close, so a button added later is disabled for viewers without anyone remembering to do it.
 */
public final class ReadOnlyGuard {

    static final String REASON = "Your role can read this but not change it.";

    /** Buttons that only close, go back, or open something to look at. Everything else counts as a change. */
    private static final Set<String> HARMLESS = Set.of(
            "Close", "Cancel", "Back", "No", "✕", "Open", "Open case", "Open Full Record", "Go To Queue", "Refresh",
            "Customize", "View all");

    private ReadOnlyGuard() {
    }

    /** BMS may also complete cases and edit invoices, so it is not read-only even without the edit role. */
    public static boolean isReadOnly(CurrentUserService user) {
        return user != null && !(user.canEdit() || user.isBms());
    }

    /** Disables one button for a read-only person. Use it where a list builds an action button for each row. */
    public static void disableIfReadOnly(Button button, CurrentUserService user) {
        if (isReadOnly(user)) {
            disable(button);
        }
    }

    /** Disables the buttons of a dialog (header, body and footer) and makes its fields read-only. */
    public static void applyTo(Dialog dialog, CurrentUserService user) {
        if (!isReadOnly(user)) {
            return;
        }

        walk(dialog, true);

        // the header and footer are not components themselves: their children are reached through the element tree
        dialog.getHeader().getElement().getChildren().forEach(e -> e.getComponent().ifPresent(c -> walk(c, true)));
        dialog.getFooter().getElement().getChildren().forEach(e -> e.getComponent().ifPresent(c -> walk(c, true)));
    }

    private static void walk(Component component, boolean fields) {
        if (component instanceof Button button) {
            if (!HARMLESS.contains(button.getText() == null ? "" : button.getText().trim())) {
                disable(button);
            }

            return;
        }

        if (component instanceof Upload upload) {
            upload.setVisible(false); // nothing to drop files onto for someone who cannot add them

            return;
        }

        if (fields && component instanceof HasValue<?, ?> field) {
            field.setReadOnly(true);
        }

        component.getChildren().forEach(child -> walk(child, fields));
    }

    private static void disable(Button button) {
        button.setEnabled(false);
        button.getElement().setAttribute("title", REASON);
    }
}
