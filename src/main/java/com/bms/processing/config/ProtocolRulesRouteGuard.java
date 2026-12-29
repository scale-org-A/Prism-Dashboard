package com.bms.processing.config;

import com.bms.processing.views.manage.ManageProtocolsView;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.NotFoundException;
import com.vaadin.flow.server.ServiceInitEvent;
import com.vaadin.flow.server.VaadinServiceInitListener;
import org.springframework.stereotype.Component;

/**
 * 10182026 Phase 2.1 refinement: while the Protocol Rules feature is switched off the page does not exist for anyone, an
 * ADMIN included. Typing the address gives the ordinary "page not found" view, the same as an address that was never there,
 * so the page cannot be probed. The page itself also stays empty when it is switched off, in case it is built before this
 * listener runs.
 */
@Component
public class ProtocolRulesRouteGuard implements VaadinServiceInitListener {

    private final FeatureFlags features;

    public ProtocolRulesRouteGuard(FeatureFlags features) {
        this.features = features;
    }

    @Override
    public void serviceInit(ServiceInitEvent event) {
        event.getSource().addUIInitListener(uiEvent -> uiEvent.getUI().addBeforeEnterListener(this::guard));
    }

    void guard(BeforeEnterEvent enter) {
        if (enter.getNavigationTarget() == ManageProtocolsView.class && !features.protocolRulesEnabled()) {
            enter.rerouteToError(NotFoundException.class);
        }
    }
}
