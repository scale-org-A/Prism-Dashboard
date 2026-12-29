package com.bms.processing.service.notification.automation;

import java.util.List;

/** A rule, template or group cannot be saved as it stands. Carries every problem found, each in words an administrator can act on. */
public class AutomationValidationException extends IllegalArgumentException {

    private final List<String> problems;

    public AutomationValidationException(List<String> problems) {
        super(String.join(" ", problems));
        this.problems = List.copyOf(problems);
    }

    public AutomationValidationException(String problem) {
        this(List.of(problem));
    }

    public List<String> problems() {
        return problems;
    }
}
