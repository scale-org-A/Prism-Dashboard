package com.bms.processing.views.error;

import com.vaadin.flow.component.html.Div;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.authorization.AuthorizationDeniedException;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What each kind of account is told, and that no technical detail can reach the screen. */
class ErrorPagesTest {

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    private static void signedInWith(String... authorities) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken("someone", null,
                Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()));
    }

    private static String text(Div div) {
        return div.getElement().getTextRecursively();
    }

    // ------------------------------------------------------------ who is told what

    @Test
    void anAccountWithNoRoleIsToldToAskForOne() {
        signedInWith("ROLE_SOMETHING_ELSE");

        String text = text(ErrorPage.refused());

        assertTrue(text.contains("Your account has no role in Prism yet"));
        assertTrue(text.contains("Ask an administrator"));
    }

    @Test
    void aSystemAdministratorWhoReadsNoPatientWorkIsToldWhyAndWhereToGo() {
        signedInWith("ROLE_SYSTEM_ADMIN");

        Div page = ErrorPage.refused();

        assertTrue(text(page).contains("does not read or change patient records"));
        assertEquals(1, page.getChildren().filter(c -> c instanceof com.vaadin.flow.component.button.Button).count());
    }

    @Test
    void aSystemAdministratorWhoAlsoReadsPatientWorkIsNotToldTheyAreOnlyAnAdministrator() {
        signedInWith("ROLE_SYSTEM_ADMIN", "ROLE_USER");

        assertTrue(text(ErrorPage.refused()).contains("You do not have access to this page"));
    }

    @Test
    void anAccountWithARoleThatLacksThisPageIsToldItsRoleDoesNotIncludeIt() {
        signedInWith("ROLE_VIEWER");

        assertTrue(text(ErrorPage.refused()).contains("Your role does not include this part of Prism"));
    }

    @Test
    void everyKindOfPatientReadingAccountCountsAsHavingARole() {
        for (String authority : new String[] {"ROLE_ADMIN", "ROLE_USER", "ROLE_VIEWER", "ROLE_BMS", "ROLE_PRISM", "GROUP_BMS", "GROUP_PRISM"}) {
            signedInWith(authority);

            assertTrue(ErrorPage.readsPatientWork(), authority);
        }

        signedInWith("ROLE_SYSTEM_ADMIN");
        assertFalse(ErrorPage.readsPatientWork());
        assertTrue(ErrorPage.isSystemAdmin());
    }

    @Test
    void withNobodySignedInNothingIsAssumed() {
        assertFalse(ErrorPage.readsPatientWork());
        assertFalse(ErrorPage.isSystemAdmin());
        assertTrue(text(ErrorPage.refused()).contains("no role"));
    }

    // ------------------------------------------------------------ no technical detail

    @Test
    void theOtherPagesAreFriendlyAndPlain() {
        String notFound = text(ErrorPage.notFound());
        String failed = text(ErrorPage.failed());

        assertTrue(notFound.contains("This page does not exist"));
        assertTrue(failed.contains("Something went wrong"));

        for (String page : new String[] {notFound, failed, text(ErrorPage.refused())}) {
            for (String leaked : new String[] {"Exception", "at com.", "Caused by", "org.spring", "Stack", "NullPointer"}) {
                assertFalse(page.contains(leaked), leaked);
            }
        }
    }

    @Test
    void everyErrorPageIsAnAlertWithAStableId() {
        assertEquals("alert", ErrorPage.notFound().getElement().getAttribute("role"));
        assertEquals("page-not-found", ErrorPage.notFound().getId().orElseThrow());
        assertEquals("page-error", ErrorPage.failed().getId().orElseThrow());
        assertEquals("access-denied", ErrorPage.refused().getId().orElseThrow());
    }

    // ------------------------------------------------------------ finding a refusal inside a wrapped exception

    @Test
    void aRefusalIsFoundInsideTheFrameworksWrapping() {
        Exception wrapped = new IllegalStateException("could not build the page",
                new RuntimeException("constructor threw", new AuthorizationDeniedException("Access Denied")));

        assertTrue(PrismErrorView.causedBy(wrapped, AccessDeniedException.class), "AuthorizationDeniedException is an AccessDeniedException");
        assertTrue(PrismErrorView.causedBy(new AccessDeniedException("x"), AccessDeniedException.class));
    }

    @Test
    void otherFailuresAreNotMistakenForARefusal() {
        assertFalse(PrismErrorView.causedBy(new RuntimeException("boom", new NullPointerException()), AccessDeniedException.class));
        assertFalse(PrismErrorView.causedBy(null, AccessDeniedException.class));
    }

    @Test
    void aCauseLoopCannotHangTheErrorPage() {
        RuntimeException a = new RuntimeException("a");
        RuntimeException b = new RuntimeException("b", a);
        a.initCause(b);

        assertFalse(PrismErrorView.causedBy(a, AccessDeniedException.class));
    }
}
