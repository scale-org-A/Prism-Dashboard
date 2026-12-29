package com.bms.processing.config;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.server.DefaultErrorHandler;
import com.vaadin.flow.server.ServiceInitEvent;
import com.vaadin.flow.server.VaadinServiceInitListener;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

/**
 * Service-layer authorization failures should read as "not permitted", not as a crash. Everything else keeps
 * Vaadin's normal handling. Only the exception type is logged for denials; no request or patient details.
 */
@Component
public class VaadinErrorHandlerConfig implements VaadinServiceInitListener {

    private static final Logger log = LoggerFactory.getLogger(VaadinErrorHandlerConfig.class);

    @Override
    public void serviceInit(ServiceInitEvent event) {
        DefaultErrorHandler fallback = new DefaultErrorHandler();

        event.getSource().addSessionInitListener(sessionInit ->
                sessionInit.getSession().setErrorHandler(errorEvent -> {
                    if (isAccessDenied(errorEvent.getThrowable())) {
                        log.warn("Access denied by the service layer");

                        UI ui = errorEvent.getComponent()
                                .flatMap(component -> component.getUI())
                                .orElseGet(UI::getCurrent);

                        if (ui != null) {
                            ui.access(() -> Notification
                                    .show("You do not have permission to do that.", 4000, Notification.Position.MIDDLE)
                                    .addThemeVariants(NotificationVariant.LUMO_ERROR));
                        }

                        return;
                    }

                    fallback.error(errorEvent);
                })
        );
    }

    static boolean isAccessDenied(Throwable throwable) {
        for (Throwable current = throwable; current != null; current = current.getCause()) {
            if (current instanceof AccessDeniedException) {
                return true;
            }

            if (current.getCause() == current) {
                break;
            }
        }

        return false;
    }
}
