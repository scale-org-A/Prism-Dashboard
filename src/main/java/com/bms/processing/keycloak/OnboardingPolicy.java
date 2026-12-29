package com.bms.processing.keycloak;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 10192026 What Keycloak is asked to do about passwords and email addresses when Prism creates an account.
 *
 * Until this existed every new account was created with the required actions {@code UPDATE_PASSWORD} and {@code VERIFY_EMAIL},
 * whatever the administrator chose. {@code VERIFY_EMAIL} makes Keycloak email the person at their first sign-in, so an account
 * whose password the administrator had set by hand still failed at login when the realm had no working mail server.
 *
 * Now nothing email-dependent is put on an account unless this policy is told to:
 * <ul>
 *   <li>{@code prism.keycloak.onboarding.required-actions}: actions stored on every new account (default none).</li>
 *   <li>{@code prism.keycloak.onboarding.email-actions}: the actions in the setup email, only when the administrator ticks
 *       "email the user a link". Default {@code UPDATE_PASSWORD,VERIFY_EMAIL}. Nothing is stored on the account for these.</li>
 *   <li>{@code prism.keycloak.onboarding.dev-mark-email-verified}: development only. New accounts are created with the email
 *       already verified, so a realm that requires verification does not need a mail server to sign in. The application refuses
 *       to start when this is set under the {@code production} profile; an address is never marked verified in production.</li>
 * </ul>
 * The realm's own "Verify email" login setting is never changed by Prism.
 */
@Component
public class OnboardingPolicy {

    /** Required actions an administrator may configure. Anything else is a typo or an attempt to add a realm-specific hook. */
    static final Set<String> KNOWN_ACTIONS = Set.of("UPDATE_PASSWORD", "VERIFY_EMAIL", "CONFIGURE_TOTP", "UPDATE_PROFILE");

    private final Set<String> accountActions;
    private final List<String> emailActions;
    private final boolean devMarkEmailVerified;

    @Autowired // two constructors (this one and the testable one below): Spring must be told which to use
    public OnboardingPolicy(
            @Value("${prism.keycloak.onboarding.required-actions:}") String accountActions,
            @Value("${prism.keycloak.onboarding.email-actions:UPDATE_PASSWORD,VERIFY_EMAIL}") String emailActions,
            @Value("${prism.keycloak.onboarding.dev-mark-email-verified:false}") boolean devMarkEmailVerified,
            Environment environment
    ) {
        this(accountActions, emailActions, devMarkEmailVerified, environment.acceptsProfiles(Profiles.of("production")));
    }

    OnboardingPolicy(String accountActions, String emailActions, boolean devMarkEmailVerified, boolean production) {
        if (devMarkEmailVerified && production) {
            throw new IllegalStateException("prism.keycloak.onboarding.dev-mark-email-verified must not be enabled under the "
                    + "production profile: a production address is only ever verified by its owner. Remove the setting.");
        }

        this.accountActions = Set.copyOf(parse(accountActions, "prism.keycloak.onboarding.required-actions"));
        this.emailActions = List.copyOf(parse(emailActions, "prism.keycloak.onboarding.email-actions"));
        this.devMarkEmailVerified = devMarkEmailVerified;
    }

    /** A policy that adds nothing: for tests that do not care. */
    public static OnboardingPolicy none() {
        return new OnboardingPolicy("", "UPDATE_PASSWORD,VERIFY_EMAIL", false, false);
    }

    /** Required actions stored on the new account. Empty unless configured. */
    public Set<String> accountActions() {
        return accountActions;
    }

    /** The actions in the setup email (the link carries them; they are not stored on the account). */
    public List<String> emailActions() {
        return emailActions;
    }

    /** True only in development, only when explicitly configured. */
    public boolean devMarkEmailVerified() {
        return devMarkEmailVerified;
    }

    private static Set<String> parse(String list, String setting) {
        Set<String> actions = Arrays.stream(list == null ? new String[0] : list.split(","))
                .map(String::trim)
                .filter(a -> !a.isEmpty())
                .map(a -> a.toUpperCase(Locale.ROOT))
                .collect(Collectors.toCollection(LinkedHashSet::new));

        for (String action : actions) {
            if (!KNOWN_ACTIONS.contains(action)) {
                throw new IllegalStateException(setting + " contains '" + action + "', which is not one of " + KNOWN_ACTIONS);
            }
        }

        return actions;
    }
}
