package com.bms.processing.views.error;

import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.ErrorParameter;
import com.vaadin.flow.router.HasErrorParameter;
import com.vaadin.flow.router.NotFoundException;
import com.vaadin.flow.server.auth.AnonymousAllowed;
import jakarta.servlet.http.HttpServletResponse;

/**
 * A page that does not exist, or that this account may not open (the framework reports both the same way, which is also
 * what keeps a page's existence from being confirmed to someone who may not see it). Replaces the framework's page, which
 * in development mode lists the application's routes.
 */
@AnonymousAllowed
public class PrismNotFoundView extends Div implements HasErrorParameter<NotFoundException> {

    @Override
    public int setErrorParameter(BeforeEnterEvent event, ErrorParameter<NotFoundException> parameter) {
        removeAll();
        add(ErrorPage.notFound());

        return HttpServletResponse.SC_NOT_FOUND;
    }
}
