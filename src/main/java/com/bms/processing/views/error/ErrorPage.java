package com.bms.processing.views.error;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a person sees when something cannot be shown. It says in plain words what happened and what to do, and it never
 * shows an exception message, a stack trace, an address or a list of the application's pages.
 */
final class ErrorPage {

    private static final Set<String> PATIENT_ACCESS = Set.of("ROLE_ADMIN", "ROLE_USER", "ROLE_VIEWER", "ROLE_BMS", "ROLE_PRISM", "GROUP_BMS", "GROUP_PRISM");

    private ErrorPage() {
    }

    private static Set<String> authorities() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        return authentication == null ? Set.of()
                : authentication.getAuthorities().stream().map(GrantedAuthority::getAuthority).collect(Collectors.toSet());
    }

    static boolean readsPatientWork() {
        return authorities().stream().anyMatch(PATIENT_ACCESS::contains);
    }

    static boolean isSystemAdmin() {
        return authorities().contains("ROLE_SYSTEM_ADMIN");
    }

    static Div page(String id, String title, String... paragraphs) {
        Div box = new Div();
        box.setId(id);
        box.getElement().setAttribute("role", "alert");
        box.getStyle().set("max-width", "42rem").set("padding", "2rem 1.5rem");

        H2 heading = new H2(title);
        heading.getStyle().set("margin-top", "0");
        box.add(heading);

        for (String text : paragraphs) {
            box.add(new Paragraph(text));
        }

        return box;
    }

    static Button go(String label, String route) {
        Button button = new Button(label, e -> UI.getCurrent().navigate(route));
        button.addThemeVariants(ButtonVariant.LUMO_PRIMARY);

        return button;
    }

    /** The explanation for someone refused a page, specific to the kind of account they have. */
    static Div refused() {
        if (isSystemAdmin() && !readsPatientWork()) {
            Div box = page("access-denied", "This area is not part of system administration",
                    "Your account administers the system, so it does not read or change patient records. "
                            + "System Health and the configuration pages are available to you.");
            box.add(go("Open System Health", "manage/health"));

            return box;
        }

        if (!readsPatientWork()) {
            return page("access-denied", "Your account has no role in Prism yet",
                    "You are signed in, but your account has not been given a role that lets you see anything here. "
                            + "Ask an administrator to give you a role (Viewer, User or Administrator), then sign in again.");
        }

        Div box = page("access-denied", "You do not have access to this page",
                "Your role does not include this part of Prism. If you need it, ask an administrator.");
        box.add(go("Back to the start", ""));

        return box;
    }

    static Div notFound() {
        Div box = page("page-not-found", "This page does not exist", "The address may be wrong or the page may have moved.");
        box.add(go("Back to the start", ""));

        return box;
    }

    static Div failed() {
        Div box = page("page-error", "Something went wrong",
                "The page could not be shown. Try again, and if it keeps happening tell an administrator.");
        box.add(go("Back to the start", ""));

        return box;
    }
}
