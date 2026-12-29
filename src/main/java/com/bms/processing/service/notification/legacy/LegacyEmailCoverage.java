package com.bms.processing.service.notification.legacy;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.automation.AutomationRuleEngine;
import com.bms.processing.service.notification.automation.RecipientRef;
import com.bms.processing.service.notification.automation.RuleRecipientResolver;
import org.springframework.stereotype.Component;

import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 10202026 Which addresses an enabled automation rule already emails about the same moment as an earlier-setup event, so that a person is
 * sent one message for it and not two (one from each mechanism). Internal component, like the other engines: it only reads configuration
 * and returns addresses; it sends nothing and the addresses never leave the service layer.
 *
 * <p>An address counts as covered only when a rule that is ON, emails, and accepts this event (its site filter, if any, matches) names it
 * directly or through a person, role, organization or saved group. Recipient kinds that depend on the case (the case operator, the
 * responsible organization, site contacts) are not resolvable without the case, so they never count as covering anybody: when in doubt the
 * earlier email is still sent, because sending twice is better than sending to nobody.
 */
@Component
public class LegacyEmailCoverage {

    private final NotificationRuleRepository rules;
    private final RecipientRefRepository refs;
    private final RuleRecipientResolver resolver;
    private final AppUserRepository users;

    public LegacyEmailCoverage(NotificationRuleRepository rules, RecipientRefRepository refs, RuleRecipientResolver resolver, AppUserRepository users) {
        this.rules = rules;
        this.refs = refs;
        this.resolver = resolver;
        this.users = users;
    }

    /** The lower-cased addresses that a rule emails for this earlier-setup event and site (empty when no rule does, or the event has no trigger). */
    public Set<String> coveredAddresses(String legacyGroup, String siteName) {
        LegacyEvent event = LegacyEvent.byKey(legacyGroup).orElse(null);

        if (event == null || event.trigger() == null) {
            return Set.of();
        }

        NotificationRequest probe = NotificationRequest.of(event.trigger().category(), "legacy-coverage").withCase(null, blankToNull(siteName), null);
        List<AppUserEntity> everyone = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
        Set<String> covered = new HashSet<>();

        for (NotificationRuleEntity rule : rules.findByTriggerAndEnabledTrueOrderByIdAsc(event.trigger())) {
            if (!rule.isDeliverEmail() || !AutomationRuleEngine.matches(rule, probe)) {
                continue;
            }

            List<RecipientRef> entries = refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.RULE, rule.getId()).stream().map(RecipientRef::of).toList();
            RuleRecipientResolver.Resolved resolved = resolver.resolve(entries, RuleRecipientResolver.Context.NONE, everyone);

            for (String subject : resolved.subjects()) {
                everyone.stream().filter(u -> u.getSubject().equals(subject)).map(AppUserEntity::getEmail).filter(e -> e != null && !e.isBlank())
                        .forEach(e -> covered.add(e.trim().toLowerCase(Locale.ROOT)));
            }

            resolved.externalEmails().forEach(e -> covered.add(e.trim().toLowerCase(Locale.ROOT)));
        }

        return covered;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
