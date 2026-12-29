package com.bms.processing.config;

import com.bms.processing.views.manage.ManageProtocolsView;
import com.bms.processing.views.SummaryView;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.NotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The Protocol Rules switch: off by default, read from {@code prism.features.protocol-rules.enabled}, and the route obeys it. */
class ProtocolRulesFeatureFlagTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(FeatureFlags.class);

    @Test
    void theFeatureIsOffWhenNothingIsConfigured() {
        runner.run(context -> assertFalse(context.getBean(FeatureFlags.class).protocolRulesEnabled()));
    }

    @Test
    void theFeatureIsOffWhenExplicitlyDisabledAndOnOnlyWhenExplicitlyEnabled() {
        runner.withPropertyValues("prism.features.protocol-rules.enabled=false")
                .run(context -> assertFalse(context.getBean(FeatureFlags.class).protocolRulesEnabled()));
        runner.withPropertyValues("prism.features.protocol-rules.enabled=true")
                .run(context -> assertTrue(context.getBean(FeatureFlags.class).protocolRulesEnabled()));
    }

    @Test
    void theApplicationShipsWithTheFeatureOff() throws Exception {
        java.util.Properties shipped = new java.util.Properties();

        try (var in = getClass().getResourceAsStream("/application.properties")) {
            shipped.load(in);
        }

        assertEquals("false", shipped.getProperty("prism.features.protocol-rules.enabled"));
    }

    @Test
    void whileOffTheRulesAddressAnswersNotFoundForEveryone() {
        BeforeEnterEvent enter = enterTargeting(ManageProtocolsView.class);

        new ProtocolRulesRouteGuard(new FeatureFlags(false)).guard(enter);

        verify(enter).rerouteToError(NotFoundException.class);
    }

    @Test
    void whenSwitchedOnTheRulesAddressIsLeftToTheNormalRoleCheck() {
        BeforeEnterEvent enter = enterTargeting(ManageProtocolsView.class);

        new ProtocolRulesRouteGuard(new FeatureFlags(true)).guard(enter);

        verify(enter, never()).rerouteToError(any(Class.class));
    }

    @Test
    void otherPagesAreNeverAffectedByTheSwitch() {
        BeforeEnterEvent enter = enterTargeting(SummaryView.class);

        new ProtocolRulesRouteGuard(new FeatureFlags(false)).guard(enter);

        verify(enter, never()).rerouteToError(any(Class.class));
    }

    @SuppressWarnings({"unchecked", "rawtypes"})
    private static BeforeEnterEvent enterTargeting(Class target) {
        BeforeEnterEvent enter = mock(BeforeEnterEvent.class);
        when(enter.getNavigationTarget()).thenReturn(target);

        return enter;
    }
}
