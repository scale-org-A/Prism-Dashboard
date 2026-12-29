package com.bms.processing.components;

import com.bms.processing.service.CurrentUserService;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.checkbox.Checkbox;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.textfield.TextField;
import com.vaadin.flow.component.upload.Upload;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** What a person who can read but not change patient work is offered. */
class ReadOnlyGuardTest {

    private static CurrentUserService user(boolean canEdit, boolean bms) {
        CurrentUserService user = mock(CurrentUserService.class);
        when(user.canEdit()).thenReturn(canEdit);
        when(user.isBms()).thenReturn(bms);

        return user;
    }

    /** A dialog with a field, a checkbox and a button in its body, and the given buttons in its footer. */
    private record Parts(Dialog dialog, TextField name, Checkbox done, Button save) {
    }

    private static Parts dialog(Button... footer) {
        Dialog dialog = new Dialog();
        TextField name = new TextField("Last name");
        Checkbox done = new Checkbox("Intake done");
        Button save = new Button("Save");

        dialog.add(new VerticalLayout(name, new Div(done, save)));
        dialog.getFooter().add(footer);

        return new Parts(dialog, name, done, save);
    }

    // ------------------------------------------------------------ who is read-only

    @Test
    void aViewerAndAnOrganizationOnlyAccountAreReadOnlyButStaffAndBmsAreNot() {
        assertTrue(ReadOnlyGuard.isReadOnly(user(false, false)));
        assertFalse(ReadOnlyGuard.isReadOnly(user(true, false)));
        assertFalse(ReadOnlyGuard.isReadOnly(user(false, true)), "BMS completes cases and edits invoices");
        assertFalse(ReadOnlyGuard.isReadOnly(user(true, true)));
        assertFalse(ReadOnlyGuard.isReadOnly(null), "no user context: leave the screen alone; the services decide");
    }

    // ------------------------------------------------------------ a dialog

    @Test
    void forAViewerEveryButtonThatChangesSomethingIsDisabledAndHarmlessOnesStayEnabled() {
        Button cancel = new Button("Cancel");
        Button move = new Button("Move Case");
        Button open = new Button("Open case");
        Button unknown = new Button("Some Future Action");
        Dialog dialog = dialog(cancel, move, open, unknown).dialog();

        ReadOnlyGuard.applyTo(dialog, user(false, false));

        assertTrue(cancel.isEnabled());
        assertTrue(open.isEnabled());
        assertFalse(move.isEnabled());
        assertFalse(unknown.isEnabled(), "fails closed: a button nobody listed is treated as a change");
        assertEquals(ReadOnlyGuard.REASON, move.getElement().getAttribute("title"));
        assertEquals(null, cancel.getElement().getAttribute("title"));
    }

    @Test
    void forAViewerTheBodyButtonsAndFieldsAreDisabledToo() {
        Parts parts = dialog();

        ReadOnlyGuard.applyTo(parts.dialog(), user(false, false));

        assertFalse(parts.save().isEnabled());
        assertTrue(parts.name().isReadOnly());
        assertTrue(parts.done().isReadOnly());
    }

    @Test
    void anUploadAreaIsHiddenForAViewer() {
        Dialog dialog = new Dialog();
        Upload upload = new Upload();
        dialog.add(new Div(upload));

        ReadOnlyGuard.applyTo(dialog, user(false, false));

        assertFalse(upload.isVisible());
    }

    @Test
    void forStaffNothingChanges() {
        Button move = new Button("Move Case");
        Parts parts = dialog(move);

        ReadOnlyGuard.applyTo(parts.dialog(), user(true, false));

        assertTrue(move.isEnabled());
        assertFalse(parts.name().isReadOnly());
        assertTrue(parts.save().isEnabled());
    }

    @Test
    void forBmsNothingChangesEitherSoCompletingCasesStillWorks() {
        Button complete = new Button("Mark Completed");
        Dialog dialog = dialog(complete).dialog();

        ReadOnlyGuard.applyTo(dialog, user(false, true));

        assertTrue(complete.isEnabled());
    }

    // ------------------------------------------------------------ one button

    @Test
    void aRowButtonIsDisabledOnlyForAReadOnlyPerson() {
        Button forViewer = new Button("Mark Received");
        Button forStaff = new Button("Mark Received");
        Button forNobody = new Button("Mark Received");

        ReadOnlyGuard.disableIfReadOnly(forViewer, user(false, false));
        ReadOnlyGuard.disableIfReadOnly(forStaff, user(true, false));
        ReadOnlyGuard.disableIfReadOnly(forNobody, null);

        assertFalse(forViewer.isEnabled());
        assertEquals(ReadOnlyGuard.REASON, forViewer.getElement().getAttribute("title"));
        assertTrue(forStaff.isEnabled());
        assertTrue(forNobody.isEnabled());
    }
}
