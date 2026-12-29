package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.EmailOutboxService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Reusable templates, one kind for each delivery channel (10202026): an EMAIL template (subject and message) and an IN_APP template (a short
 * title and a short message). Create, edit, duplicate, switch off, delete (with a safeguard), preview with synthetic data and, for an email
 * template, send a test email. Every method needs {@code canManageAutomation}; the check is made here, so it holds whichever screen calls.
 *
 * A template is plain text with placeholders from {@link TemplateVariable}; saving refuses anything else, an HTML tag, a
 * patient placeholder in a subject, and patient placeholders at all unless the installation allows them. A template that rules
 * depend on cannot be deleted or switched off until the rules are moved to another template, in the same step.
 */
@Service
public class NotificationTemplateService {

    /** A template with the rules that use it. */
    public record Row(NotificationTemplateEntity template, long rules, long enabledRules) {
    }

    /**
     * The editable fields. {@code id} null creates. For an in-app template {@code subject} is the title and {@code body} the message.
     * The channel of a saved template cannot be changed: write a new template instead.
     */
    public record Draft(Long id, String name, String description, String subject, String body, boolean active, TemplateChannel channel) {

        /** An email template (what every template was before there were channels). */
        public Draft(Long id, String name, String description, String subject, String body, boolean active) {
            this(id, name, description, subject, body, active, TemplateChannel.EMAIL);
        }

        public TemplateChannel channelOrEmail() {
            return channel == null ? TemplateChannel.EMAIL : channel;
        }
    }

    /** What an email built from a template looks like with synthetic data, and what is wrong with it. */
    public record Preview(String subject, String body, List<String> problems, List<String> willBeBlank) {
    }

    private final NotificationTemplateRepository templates;
    private final NotificationRuleRepository rules;
    private final AppUserRepository users;
    private final AutomationRuleEngine engine;
    private final EmailOutboxService outbox;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;
    private final Set<String> approvedTestAddresses;

    public NotificationTemplateService(
            NotificationTemplateRepository templates,
            NotificationRuleRepository rules,
            AppUserRepository users,
            AutomationRuleEngine engine,
            EmailOutboxService outbox,
            AuditEventService audit,
            CurrentUserService currentUser,
            Clock clock,
            @Value("${prism.notifications.test-email-addresses:}") String approvedTestAddresses
    ) {
        this.templates = templates;
        this.rules = rules;
        this.users = users;
        this.engine = engine;
        this.outbox = outbox;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
        this.approvedTestAddresses = Arrays.stream(approvedTestAddresses.split("[,;\\s]+")).map(s -> s.trim().toLowerCase(Locale.ROOT))
                .filter(s -> !s.isEmpty()).collect(Collectors.toSet());
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<Row> list() {
        Map<Long, List<NotificationRuleEntity>> byTemplate = new java.util.HashMap<>();

        for (NotificationRuleEntity rule : rules.findAll()) {
            if (rule.getTemplateId() != null) {
                byTemplate.computeIfAbsent(rule.getTemplateId(), k -> new ArrayList<>()).add(rule);
            }

            if (rule.getInAppTemplateId() != null) {
                byTemplate.computeIfAbsent(rule.getInAppTemplateId(), k -> new ArrayList<>()).add(rule);
            }
        }

        return templates.findAllByOrderByNameAsc().stream().map(t -> {
            List<NotificationRuleEntity> used = byTemplate.getOrDefault(t.getId(), List.of());

            return new Row(t, used.size(), used.stream().filter(NotificationRuleEntity::isEnabled).count());
        }).toList();
    }

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Optional<NotificationTemplateEntity> get(Long id) {
        return templates.findById(id);
    }

    /** The rules that use a template (so an administrator can see what a change affects). */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<NotificationRuleEntity> rulesUsing(Long templateId) {
        List<NotificationRuleEntity> using = new ArrayList<>(rules.findByTemplateId(templateId));

        rules.findByInAppTemplateId(templateId).stream().filter(r -> using.stream().noneMatch(u -> u.getId().equals(r.getId()))).forEach(using::add);

        return using;
    }

    // ------------------------------------------------------------------ writing

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<String> validate(Draft draft) {
        List<String> problems = new ArrayList<>();
        String name = draft.name() == null ? "" : draft.name().trim();

        if (name.isEmpty()) {
            problems.add("Give the template a name.");
        } else if (name.length() > 100) {
            problems.add("The name is longer than 100 characters.");
        } else {
            templates.findByNameIgnoreCase(name).filter(t -> !t.getId().equals(draft.id()))
                    .ifPresent(t -> problems.add("Another template is already called \"" + name + "\"."));
        }

        if (draft.description() != null && draft.description().length() > 500) {
            problems.add("The description is longer than 500 characters.");
        }

        if (draft.id() != null) {
            templates.findById(draft.id()).filter(t -> t.getChannel() != draft.channelOrEmail()).ifPresent(t -> problems.add(
                    "A template's channel cannot be changed. Create a new " + draft.channelOrEmail().label().toLowerCase(Locale.ROOT) + " template instead."));
        }

        if (draft.channelOrEmail() == TemplateChannel.IN_APP) {
            problems.addAll(TemplateRenderer.inAppProblems(draft.subject(), true));
            problems.addAll(TemplateRenderer.inAppProblems(draft.body(), false));
        } else {
            problems.addAll(TemplateRenderer.problems(draft.subject(), true, engine.phiInEmailEnabled()));
            problems.addAll(TemplateRenderer.problems(draft.body(), false, engine.phiInEmailEnabled()));
        }

        return problems;
    }

    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public NotificationTemplateEntity save(Draft draft) {
        List<String> problems = validate(draft);

        if (!problems.isEmpty()) {
            throw new AutomationValidationException(problems);
        }

        boolean isNew = draft.id() == null;
        NotificationTemplateEntity t = isNew ? new NotificationTemplateEntity()
                : templates.findById(draft.id()).orElseThrow(() -> new IllegalArgumentException("That template no longer exists."));

        if (!isNew && !draft.active() && t.isActive()) {
            refuseWhileEnabledRulesUse(t, "switch off");
        }

        t.setName(draft.name().trim());
        t.setDescription(blankToNull(draft.description()));
        t.setSubject(draft.subject().trim());
        t.setBody(draft.body().strip());
        t.setActive(draft.active());
        t.setChannel(draft.channelOrEmail());
        t.setUpdatedBy(currentUser.getUsername());
        t.setUpdatedAt(clock.instant());

        if (isNew) {
            t.setCreatedBy(currentUser.getUsername());
            t.setCreatedAt(clock.instant());
        }

        NotificationTemplateEntity saved = templates.saveAndFlush(t);
        audit.logEvent(null, "NOTIFICATION_TEMPLATE_CHANGED", saved.getChannel().label() + " template \"" + saved.getName() + "\" " + (isNew ? "created" : "changed"),
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public NotificationTemplateEntity duplicate(Long id) {
        NotificationTemplateEntity source = templates.findById(id).orElseThrow(() -> new IllegalArgumentException("That template no longer exists."));
        String name = "Copy of " + source.getName();
        int n = 2;

        while (templates.findByNameIgnoreCase(name).isPresent() || name.length() > 100) {
            name = "Copy " + n++ + " of " + source.getName();

            if (name.length() > 100) {
                name = name.substring(0, 100);
            }
        }

        NotificationTemplateEntity copy = new NotificationTemplateEntity();
        copy.setName(name);
        copy.setDescription(source.getDescription());
        copy.setSubject(source.getSubject());
        copy.setBody(source.getBody());
        copy.setChannel(source.getChannel());
        copy.setActive(false); // a copy is a draft until someone has read it
        copy.setCreatedBy(currentUser.getUsername());
        copy.setCreatedAt(clock.instant());
        copy.setUpdatedBy(currentUser.getUsername());
        copy.setUpdatedAt(clock.instant());

        NotificationTemplateEntity saved = templates.saveAndFlush(copy);
        audit.logEvent(null, "NOTIFICATION_TEMPLATE_CHANGED", saved.getChannel().label() + " template \"" + saved.getName() + "\" created as a copy of \"" + source.getName() + "\"",
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public NotificationTemplateEntity setActive(Long id, boolean active) {
        NotificationTemplateEntity t = templates.findById(id).orElseThrow(() -> new IllegalArgumentException("That template no longer exists."));

        if (!active && t.isActive()) {
            refuseWhileEnabledRulesUse(t, "switch off");
        }

        t.setActive(active);
        t.setUpdatedBy(currentUser.getUsername());
        t.setUpdatedAt(clock.instant());

        NotificationTemplateEntity saved = templates.saveAndFlush(t);
        audit.logEvent(null, "NOTIFICATION_TEMPLATE_CHANGED", saved.getChannel().label() + " template \"" + saved.getName() + "\" " + (active ? "switched on" : "switched off"),
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    /**
     * Deletes a template. If rules use it the deletion is refused, unless {@code moveRulesTo} names another active template: the
     * rules are then moved to it, in the same transaction, and the template is deleted.
     */
    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public void delete(Long id, Long moveRulesTo) {
        NotificationTemplateEntity t = templates.findById(id).orElseThrow(() -> new IllegalArgumentException("That template no longer exists."));
        List<NotificationRuleEntity> using = rulesUsing(id);

        if (!using.isEmpty()) {
            if (moveRulesTo == null) {
                throw new AutomationValidationException("These rules use the template: " + names(using)
                        + ". Choose another template for them, or change the rules first.");
            }

            NotificationTemplateEntity target = templates.findById(moveRulesTo).filter(NotificationTemplateEntity::isActive)
                    .filter(other -> !other.getId().equals(id))
                    .filter(other -> other.getChannel() == t.getChannel())
                    .orElseThrow(() -> new AutomationValidationException("Choose another " + t.getChannel().label().toLowerCase(Locale.ROOT)
                            + " template that is switched on to move the rules to."));

            using.forEach(r -> {
                if (t.getChannel() == TemplateChannel.IN_APP) {
                    r.setInAppTemplateId(target.getId());
                } else {
                    r.setTemplateId(target.getId());
                }

                r.setUpdatedBy(currentUser.getUsername());
                r.setUpdatedAt(clock.instant());
            });
            rules.saveAll(using);
            audit.logEvent(null, "NOTIFICATION_RULE_CHANGED", using.size() + " rule(s) moved from template \"" + t.getName() + "\" to \"" + target.getName() + "\"",
                    null, null, currentUser.getUsername(), false);
        }

        templates.delete(t);
        audit.logEvent(null, "NOTIFICATION_TEMPLATE_CHANGED", t.getChannel().label() + " template \"" + t.getName() + "\" deleted", null, null, currentUser.getUsername(), false);
    }

    private void refuseWhileEnabledRulesUse(NotificationTemplateEntity t, String what) {
        List<NotificationRuleEntity> enabled = rulesUsing(t.getId()).stream().filter(NotificationRuleEntity::isEnabled).toList();

        if (!enabled.isEmpty()) {
            throw new AutomationValidationException("Rules that are switched on use this template, so it cannot be left to " + what + " yet: "
                    + names(enabled) + ". Switch those rules off or give them another template first.");
        }
    }

    // ------------------------------------------------------------------ preview and test

    /**
     * What the email would look like with sample data, for the trigger given (or any, if null). Placeholders that have no value for
     * that trigger are listed, so an administrator sees what will come out blank.
     */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Preview preview(String subject, String body, NotificationTrigger trigger) {
        List<String> problems = new ArrayList<>();
        problems.addAll(TemplateRenderer.problems(subject, true, engine.phiInEmailEnabled()));
        problems.addAll(TemplateRenderer.problems(body, false, engine.phiInEmailEnabled()));

        Map<TemplateVariable, String> values = new EnumMap<>(TemplateVariable.class);
        List<String> blank = new ArrayList<>();

        for (TemplateVariable v : TemplateVariable.values()) {
            boolean available = trigger == null || v.availableFor(trigger);

            if (v.phi() && !engine.phiInEmailEnabled()) {
                continue; // never filled in
            }

            if (available) {
                // the event is named for the trigger being previewed, so "{{event}}" reads like the real thing
                values.put(v, v == TemplateVariable.EVENT && trigger != null ? trigger.label() : v.sample());
            }
        }

        Set<TemplateVariable> used = new java.util.LinkedHashSet<>(TemplateRenderer.used(subject));
        used.addAll(TemplateRenderer.used(body));
        used.stream().filter(v -> !values.containsKey(v)).forEach(v -> blank.add(v.placeholder()));

        return new Preview(TemplateRenderer.render(subject, values, true), TemplateRenderer.render(body, values, false), problems, blank);
    }

    /**
     * 10202026 What an in-app notification would say with sample data (title and message in the {@link Preview}'s subject and body), and
     * what is wrong with it. Patient placeholders and the sign-in link are refused, not previewed: a notification never carries them.
     */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Preview previewInApp(String title, String message, NotificationTrigger trigger) {
        List<String> problems = new ArrayList<>();
        problems.addAll(TemplateRenderer.inAppProblems(title, true));
        problems.addAll(TemplateRenderer.inAppProblems(message, false));

        Map<TemplateVariable, String> values = new EnumMap<>(TemplateVariable.class);
        List<String> blank = new ArrayList<>();

        for (TemplateVariable v : TemplateVariable.values()) {
            if (v.allowedInApp() && (trigger == null || v.availableFor(trigger))) {
                values.put(v, v == TemplateVariable.EVENT && trigger != null ? trigger.label() : v.sample());
            }
        }

        Set<TemplateVariable> used = new java.util.LinkedHashSet<>(TemplateRenderer.used(title));
        used.addAll(TemplateRenderer.used(message));
        used.stream().filter(v -> v.allowedInApp() && !values.containsKey(v)).forEach(v -> blank.add(v.placeholder()));

        return new Preview(TemplateRenderer.renderInApp(title, values, true), TemplateRenderer.renderInApp(message, values, false), problems, blank);
    }

    /**
     * Queues a test email built from a template and synthetic data. It can go only to the signed-in administrator's own address or
     * to an address the installation has approved ({@code prism.notifications.test-email-addresses}); anything else is refused, so a
     * template cannot be used to send mail to a stranger. The email carries no real patient data, and the audit record names neither
     * the address nor any content.
     */
    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public void sendTest(Long templateId, String destination) {
        NotificationTemplateEntity t = templates.findById(templateId).orElseThrow(() -> new IllegalArgumentException("That template no longer exists."));
        String to = destination == null ? "" : destination.trim().toLowerCase(Locale.ROOT);

        if (t.getChannel() != TemplateChannel.EMAIL) {
            throw new AutomationValidationException("Only an email template can be sent as a test email.");
        }

        if (!RuleRecipientResolver.validAddress(to)) {
            throw new AutomationValidationException("Enter a valid email address.");
        }

        Optional<AppUserEntity> me = users.findBySubject(currentUser.getActorId());
        boolean own = me.map(AppUserEntity::getEmail).map(e -> e.trim().toLowerCase(Locale.ROOT)).filter(to::equals).isPresent();

        if (!own && !approvedTestAddresses.contains(to)) {
            throw new AutomationValidationException("A test email can only be sent to your own address or to an address that has been approved "
                    + "for testing in the installation's settings.");
        }

        Preview p = preview(t.getSubject(), t.getBody(), null);

        if (!p.problems().isEmpty()) {
            throw new AutomationValidationException(p.problems());
        }

        outbox.enqueue(List.of(to), List.of(), "[TEST] " + p.subject(), p.body() + "\n\n-- This is a test email built from sample data. --", null, null, null);
        audit.logEvent(null, "NOTIFICATION_TEMPLATE_TEST", "A test email was queued for template \"" + t.getName() + "\"", null, null,
                currentUser.getUsername(), false);
    }

    private static String names(List<NotificationRuleEntity> list) {
        return list.stream().map(r -> "\"" + r.getName() + "\"").collect(Collectors.joining(", "));
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
