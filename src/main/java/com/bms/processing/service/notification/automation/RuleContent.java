package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.TemplateChannel;

/**
 * 10202026 What a rule says on each channel, decided in one place and independently: the email from the rule's email words or its email
 * template, the in-app notification from the rule's in-app words or its in-app template. The two channels never borrow from each other,
 * so a rule can say "New imaging study received" by email and "Study received" in the app.
 *
 * <p>Order of preference for each part (subject, message, title): the words written on the rule itself, then the template, then (email only)
 * the built-in generic fallback. For an in-app notification there is no fallback here: no content means "keep the text the event itself
 * carries", which is what a rule without content has always done.
 *
 * <p>Pure: the template is passed in already looked up, and a missing, switched-off or wrong-channel template is passed as null, so a
 * deleted template can never break a rule.
 */
public final class RuleContent {

    /** The subject and the message of an email. Never empty: the generic fallback fills what neither the rule nor a template supplies. */
    public record Email(String subject, String body) {
    }

    /** The title and the message of an in-app notification; either may be null, meaning "keep the event's own text". */
    public record InApp(String title, String message) {

        public boolean isEmpty() {
            return title == null && message == null;
        }
    }

    private RuleContent() {
    }

    public static Email email(NotificationRuleEntity rule, NotificationTemplateEntity template) {
        NotificationTemplateEntity usable = usable(template, TemplateChannel.EMAIL);

        return new Email(
                firstNonBlank(rule.getEmailSubjectOverride(), usable == null ? null : usable.getSubject(), DefaultTemplates.FALLBACK_SUBJECT),
                firstNonBlank(rule.getEmailBodyOverride(), usable == null ? null : usable.getBody(), DefaultTemplates.FALLBACK_BODY));
    }

    public static InApp inApp(NotificationRuleEntity rule, NotificationTemplateEntity template) {
        NotificationTemplateEntity usable = usable(template, TemplateChannel.IN_APP);

        return new InApp(
                firstNonBlank(rule.getInAppTitleOverride(), usable == null ? null : usable.getSubject(), null),
                firstNonBlank(rule.getInAppMessageOverride(), usable == null ? null : usable.getBody(), null));
    }

    /** A template is used only while it is switched on and written for this channel. */
    private static NotificationTemplateEntity usable(NotificationTemplateEntity template, TemplateChannel channel) {
        return template != null && template.isActive() && template.getChannel() == channel ? template : null;
    }

    private static String firstNonBlank(String first, String second, String third) {
        if (first != null && !first.isBlank()) {
            return first.strip();
        }

        if (second != null && !second.isBlank()) {
            return second.strip();
        }

        return third;
    }
}
