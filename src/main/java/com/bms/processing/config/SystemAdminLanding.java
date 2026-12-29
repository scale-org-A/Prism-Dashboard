package com.bms.processing.config;

import com.bms.processing.layouts.NavigationAccess.Principals;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.views.SummaryView;
import com.bms.processing.views.manage.SystemHealthView;
import com.vaadin.flow.server.ServiceInitEvent;
import com.vaadin.flow.server.VaadinServiceInitListener;
import org.springframework.stereotype.Component;

/**
 * 10162026 Phase 2.1: the Summary is patient work. An account that only administers the system reads no patient data, so
 * opening the start address would end in a refusal page, which is drawn without the menu. Such an account is sent to System
 * Health instead, where the Administration section of the menu is in view. The listener runs before the Summary page is built,
 * so nothing patient-related is touched. It only redirects; it does not grant anything.
 */
@Component
public class SystemAdminLanding implements VaadinServiceInitListener {

    private final CurrentUserService currentUser;

    public SystemAdminLanding(CurrentUserService currentUser) {
        this.currentUser = currentUser;
    }

    @Override
    public void serviceInit(ServiceInitEvent event) {
        event.getSource().addUIInitListener(uiEvent -> uiEvent.getUI().addBeforeEnterListener(enter -> {
            if (enter.getNavigationTarget() == SummaryView.class && landsOnHealth(Principals.of(currentUser))) {
                enter.forwardTo(SystemHealthView.class);
            }
        }));
    }

    /** True for an account that administers the system but reads no patient work. */
    static boolean landsOnHealth(Principals who) {
        return who.systemAdmin() && !who.canReadCases();
    }
}
