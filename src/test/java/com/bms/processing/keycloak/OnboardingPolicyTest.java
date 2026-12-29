package com.bms.processing.keycloak;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What Keycloak is asked to put on a new account, and the one setting that must never be on in production. */
class OnboardingPolicyTest {

    @Test
    void byDefaultNothingIsStoredOnTheAccountAndNothingIsMarkedVerified() {
        var policy = new OnboardingPolicy("", "UPDATE_PASSWORD,VERIFY_EMAIL", false, false);

        assertTrue(policy.accountActions().isEmpty());
        assertFalse(policy.devMarkEmailVerified());
        assertEquals(List.of("UPDATE_PASSWORD", "VERIFY_EMAIL"), policy.emailActions());
    }

    @Test
    void actionsAreOnlyWhatWasConfiguredAndAreNormalised() {
        var policy = new OnboardingPolicy(" update_password , ", "update_password", false, false);

        assertEquals(Set.of("UPDATE_PASSWORD"), policy.accountActions());
        assertEquals(List.of("UPDATE_PASSWORD"), policy.emailActions());
    }

    @Test
    void anUnknownActionIsRefusedAtStartupRatherThanSentToKeycloak() {
        var ex = assertThrows(IllegalStateException.class, () -> new OnboardingPolicy("DELETE_ACCOUNT", "UPDATE_PASSWORD", false, false));

        assertTrue(ex.getMessage().contains("prism.keycloak.onboarding.required-actions"));
        assertThrows(IllegalStateException.class, () -> new OnboardingPolicy("", "NOT_A_THING", false, false));
    }

    @Test
    void markingEmailsVerifiedIsAllowedInDevelopmentWhenExplicitlyConfigured() {
        assertTrue(new OnboardingPolicy("", "UPDATE_PASSWORD", true, false).devMarkEmailVerified());
    }

    @Test
    void markingEmailsVerifiedIsRefusedUnderTheProductionProfile() {
        var ex = assertThrows(IllegalStateException.class, () -> new OnboardingPolicy("", "UPDATE_PASSWORD", true, true));

        assertTrue(ex.getMessage().contains("dev-mark-email-verified"));
        assertTrue(ex.getMessage().contains("production"));
    }

    @Test
    void springBuildsThePolicyFromPropertiesAndRefusesToStartInProductionWithTheDevelopmentSetting() {
        var runner = new org.springframework.boot.test.context.runner.ApplicationContextRunner().withUserConfiguration(OnboardingPolicy.class);

        runner.run(context -> {
            assertTrue(context.getStartupFailure() == null, "the application must be able to build the policy with no properties at all");
            assertTrue(context.getBean(OnboardingPolicy.class).accountActions().isEmpty());
        });

        runner.withPropertyValues("prism.keycloak.onboarding.required-actions=UPDATE_PASSWORD",
                        "prism.keycloak.onboarding.dev-mark-email-verified=true")
                .run(context -> {
                    assertEquals(Set.of("UPDATE_PASSWORD"), context.getBean(OnboardingPolicy.class).accountActions());
                    assertTrue(context.getBean(OnboardingPolicy.class).devMarkEmailVerified());
                });

        runner.withPropertyValues("prism.keycloak.onboarding.dev-mark-email-verified=true")
                .withInitializer(c -> c.getEnvironment().setActiveProfiles("production"))
                .run(context -> assertTrue(context.getStartupFailure() != null, "production must refuse to start"));
    }

    @Test
    void theProductionProfileIsReadFromTheEnvironment() {
        var production = new MockEnvironment();
        production.setActiveProfiles("production");

        assertThrows(IllegalStateException.class, () -> new OnboardingPolicy("", "UPDATE_PASSWORD", true, production));
        assertFalse(new OnboardingPolicy("", "UPDATE_PASSWORD", false, production).devMarkEmailVerified());
        assertTrue(new OnboardingPolicy("", "UPDATE_PASSWORD", true, new MockEnvironment()).devMarkEmailVerified());
    }
}
