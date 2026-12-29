package com.bms.processing.service.notification.legacy;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationRecipientEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailTemplateRepository;
import com.bms.processing.repository.NotificationRecipientRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.automation.AutomationValidationException;
import com.bms.processing.service.notification.automation.NotificationRuleService;
import com.bms.processing.service.notification.automation.NotificationRuleService.Draft;
import com.bms.processing.service.notification.automation.RecipientRef;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * 10202026 The earlier email setup (patient created, processed, completed and error emails to a list of addresses) seen from Alerts: what is
 * configured and whether an automation rule now covers it, converting an event into an automation rule, and switching the earlier emails of
 * an event off. The earlier emails keep working exactly as they did until an administrator chooses otherwise; nothing here runs by itself.
 *
 * <p>Every method needs {@code canManageAutomation}. Addresses are shown to nobody: a row says how many, never who. The audit trail records
 * the event and the number, never an address.
 */
@Service
public class LegacyEmailService {

    /** One earlier-setup event as the Alerts page lists it. */
    public record Row(LegacyEvent event, long recipients, long enabledRecipients, boolean ownTemplate, long rulesOn, boolean converted) {

        /** Still sends: somebody is enabled to receive it. */
        public boolean sending() {
            return enabledRecipients > 0;
        }
    }

    private static final String STARTER = "Generic alert (no patient information)";

    private final NotificationRecipientRepository recipients;
    private final EmailTemplateRepository legacyTemplates;
    private final NotificationRuleRepository rules;
    private final NotificationTemplateRepository templates;
    private final AppUserRepository users;
    private final NotificationRuleService ruleService;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;

    public LegacyEmailService(NotificationRecipientRepository recipients, EmailTemplateRepository legacyTemplates, NotificationRuleRepository rules,
                              NotificationTemplateRepository templates, AppUserRepository users, NotificationRuleService ruleService, AuditEventService audit,
                              CurrentUserService currentUser) {
        this.recipients = recipients;
        this.legacyTemplates = legacyTemplates;
        this.rules = rules;
        this.templates = templates;
        this.users = users;
        this.ruleService = ruleService;
        this.audit = audit;
        this.currentUser = currentUser;
    }

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<Row> list() {
        Map<String, List<NotificationRecipientEntity>> byGroup = new LinkedHashMap<>();

        for (NotificationRecipientEntity r : recipients.findAll()) {
            byGroup.computeIfAbsent(r.getGroupName(), k -> new ArrayList<>()).add(r);
        }

        List<Row> rows = new ArrayList<>();

        for (LegacyEvent event : LegacyEvent.values()) {
            List<NotificationRecipientEntity> members = byGroup.getOrDefault(event.key(), List.of());
            long enabled = members.stream().filter(r -> Boolean.TRUE.equals(r.getEnabled())).count();
            boolean own = legacyTemplates.findByTemplateKey(event.key()).filter(t -> !Boolean.FALSE.equals(t.getEnabled())).isPresent();
            long rulesOn = event.trigger() == null ? 0
                    : rules.findByTriggerAndEnabledTrueOrderByIdAsc(event.trigger()).stream().filter(NotificationRuleEntity::isDeliverEmail).count();
            boolean converted = event.trigger() != null && rules.findByNameIgnoreCase(ruleName(event)).isPresent();

            rows.add(new Row(event, members.size(), enabled, own, rulesOn, converted));
        }

        return rows;
    }

    /**
     * Makes an automation rule from an earlier-setup event: the same event, the same people (the directory people they are, the rest as outside
     * addresses), email only, and the starter template without patient information. The rule is created SWITCHED OFF: an administrator reads
     * it, and the day it is switched on, those addresses get the new email and no longer the earlier one (see {@link LegacyEmailCoverage}).
     * Converting again is refused while the rule exists.
     */
    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public NotificationRuleEntity convertToRule(String eventKey) {
        LegacyEvent event = LegacyEvent.byKey(eventKey).orElseThrow(() -> new IllegalArgumentException("That is not an earlier email event."));

        if (event.trigger() == null) {
            throw new AutomationValidationException("There is no automation trigger for \"" + event.label() + "\" emails yet, so they cannot be converted.");
        }

        String name = ruleName(event);

        if (rules.findByNameIgnoreCase(name).isPresent()) {
            throw new AutomationValidationException("\"" + name + "\" already exists. Open it from Automation Rules.");
        }

        List<NotificationRecipientEntity> members = recipients.findAll().stream()
                .filter(r -> event.key().equals(r.getGroupName()) && Boolean.TRUE.equals(r.getEnabled()) && r.getEmailAddress() != null && !r.getEmailAddress().isBlank())
                .toList();

        if (members.isEmpty()) {
            throw new AutomationValidationException("Nobody is set up to receive \"" + event.label() + "\" emails, so there is nothing to convert.");
        }

        List<AppUserEntity> directory = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
        List<RecipientRef> refs = new ArrayList<>();

        for (NotificationRecipientEntity m : members) {
            String address = m.getEmailAddress().trim().toLowerCase(Locale.ROOT);
            Optional<AppUserEntity> person = directory.stream().filter(u -> u.getEmail() != null && u.getEmail().trim().equalsIgnoreCase(address)).findFirst();
            RecipientRef ref = person.map(u -> RecipientRef.user(u.getSubject())).orElseGet(() -> RecipientRef.external(address));

            if (refs.stream().noneMatch(r -> r.equals(ref))) {
                refs.add(ref);
            }
        }

        Long template = templates.findByNameIgnoreCase(STARTER).filter(t -> t.isActive() && t.getChannel() == TemplateChannel.EMAIL)
                .map(NotificationTemplateEntity::getId).orElse(null);

        NotificationRuleEntity saved = ruleService.save(new Draft(null, name, "Made from the earlier email setup for \"" + event.label()
                + "\" emails. It is off until it has been read and switched on.", event.trigger(), false, List.of(), null, null, null, false, true, template, refs,
                null, List.of(), null));

        audit.logEvent(null, "LEGACY_EMAIL_CONVERTED", "The earlier \"" + event.label() + "\" emails were converted to an automation rule (switched off) with "
                + refs.size() + " recipient(s)", null, null, currentUser.getUsername(), false);

        return saved;
    }

    /** Stops the earlier emails of one event: its recipients stay on file but are switched off. Bring them back by making a rule. */
    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public int switchOff(String eventKey) {
        LegacyEvent event = LegacyEvent.byKey(eventKey).orElseThrow(() -> new IllegalArgumentException("That is not an earlier email event."));
        int changed = 0;

        for (NotificationRecipientEntity r : recipients.findAll()) {
            if (event.key().equals(r.getGroupName()) && Boolean.TRUE.equals(r.getEnabled())) {
                r.setEnabled(false);
                recipients.save(r);
                changed++;
            }
        }

        audit.logEvent(null, "LEGACY_EMAIL_SWITCHED_OFF", "The earlier \"" + event.label() + "\" emails were switched off for " + changed + " recipient(s)",
                null, null, currentUser.getUsername(), false);

        return changed;
    }

    /** The name the converted rule gets, also how the page knows an event has been converted. */
    public static String ruleName(LegacyEvent event) {
        return "Earlier email setup: " + event.label();
    }
}
