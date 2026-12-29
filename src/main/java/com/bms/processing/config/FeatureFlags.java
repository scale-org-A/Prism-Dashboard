package com.bms.processing.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 10182026 Phase 2.1 refinement: switches for features that are built but not ready to be shown. A switch only hides the
 * user interface (menu entry and page); services, entities, migrations and tests of the feature stay in place so it can be
 * turned on again with one property and no code change.
 */
@Component
public class FeatureFlags {

    private final boolean protocolRules;

    public FeatureFlags(@Value("${prism.features.protocol-rules.enabled:false}") boolean protocolRules) {
        this.protocolRules = protocolRules;
    }

    /** Protocol Rules is still under development: off unless {@code prism.features.protocol-rules.enabled=true}. */
    public boolean protocolRulesEnabled() {
        return protocolRules;
    }
}
