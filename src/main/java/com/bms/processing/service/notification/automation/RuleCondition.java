package com.bms.processing.service.notification.automation;

/**
 * The typed filters a rule may add to its trigger. Each one is matched by the rule engine against facts the event carries; there
 * is no free-form expression. Which ones apply to a trigger is listed in {@link NotificationTrigger#conditions()}.
 */
public enum RuleCondition {
    SITE("Only for these sites", "Leave empty for every site."),
    ORDER_TYPE("Only for this order type", "CD or download links; leave empty for both."),
    VENDOR("Only for this vendor", "IMEKA, DuraMap or Neuroreader; leave empty for all three."),
    APPROACHING_HOURS("How early to warn (operating hours before the deadline)", "Between 1 and 29 hours.");

    private final String label;
    private final String hint;

    RuleCondition(String label, String hint) {
        this.label = label;
        this.hint = hint;
    }

    public String label() {
        return label;
    }

    public String hint() {
        return hint;
    }
}
