package com.bms.processing.keycloak;

import java.util.List;
import java.util.Optional;

/**
 * 10192026 What happened, step by step, when an account was created or its setup was finished. Account creation, required-action
 * configuration, role assignment, organization assignment and email delivery fail for different reasons and are repaired in
 * different places, so each is reported on its own. The messages are written for administrators and contain no secrets.
 *
 * Once the account exists a later failure does not throw: the account is real, so the caller gets the steps and shows which
 * ones still need doing. Only a failure before the account exists (validation, a duplicate, Keycloak down) throws.
 */
public record AccountSetupResult(String userId, String username, List<Step> steps) {

    public enum StepName {
        ACCOUNT("Account"),
        REQUIRED_ACTIONS("Sign-in requirements"),
        ROLE("Application role"),
        ORGANIZATION("Organization"),
        PASSWORD("Temporary password"),
        EMAIL("Setup email");

        private final String label;

        StepName(String label) {
            this.label = label;
        }

        public String label() {
            return label;
        }
    }

    public enum Status {
        DONE,
        FAILED,
        /** Nothing to do (not requested, or nothing configured). */
        SKIPPED,
        /** Not attempted because an earlier step failed; a retry will do it. */
        HELD
    }

    public record Step(StepName name, Status status, String message) {
    }

    public Optional<Step> step(StepName name) {
        return steps.stream().filter(s -> s.name() == name).findFirst();
    }

    public Status status(StepName name) {
        return step(name).map(Step::status).orElse(Status.SKIPPED);
    }

    /** True when nothing failed or is held back. */
    public boolean complete() {
        return steps.stream().noneMatch(s -> s.status() == Status.FAILED || s.status() == Status.HELD);
    }

    /** The account exists but something still needs doing. */
    public boolean partial() {
        return !complete();
    }
}
