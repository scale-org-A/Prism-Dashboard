package com.bms.processing.views.error;

import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.ErrorParameter;
import com.vaadin.flow.router.HasErrorParameter;
import com.vaadin.flow.server.auth.AnonymousAllowed;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;

/**
 * Shown when opening a page fails. A refusal (the service layer says the account may not read this) becomes an explanation
 * suited to the kind of account; anything else becomes a plain "something went wrong". Only the exception's type is
 * logged, never its message, and nothing about the failure reaches the screen.
 *
 * Constructor failures arrive wrapped (the framework builds pages as beans), so the cause chain is searched for the refusal.
 */
@AnonymousAllowed
public class PrismErrorView extends Div implements HasErrorParameter<Exception> {

    private static final Logger log = LoggerFactory.getLogger(PrismErrorView.class);

    @Override
    public int setErrorParameter(BeforeEnterEvent event, ErrorParameter<Exception> parameter) {
        Throwable caught = parameter.getCaughtException();
        boolean refused = causedBy(caught, AccessDeniedException.class);

        if (!refused) {
            log.warn("A page failed to open ({})", rootType(caught));
        }

        removeAll();
        Component content = refused ? ErrorPage.refused() : ErrorPage.failed();
        add(content);

        return refused ? HttpServletResponse.SC_FORBIDDEN : HttpServletResponse.SC_INTERNAL_SERVER_ERROR;
    }

    static boolean causedBy(Throwable throwable, Class<? extends Throwable> type) {
        int depth = 0;

        for (Throwable t = throwable; t != null && depth < 20; t = t.getCause(), depth++) {
            if (type.isInstance(t)) {
                return true;
            }
        }

        return false;
    }

    private static String rootType(Throwable throwable) {
        Throwable t = throwable;

        for (int i = 0; t != null && t.getCause() != null && t.getCause() != t && i < 20; i++) {
            t = t.getCause();
        }

        return t == null ? "unknown" : t.getClass().getSimpleName();
    }
}
