package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.entity.RecipientRefEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.entity.RuleHitEntity;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.OrderType;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.model.Vendor;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientGroupRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.RuleHitRepository;
import com.bms.processing.repository.SiteRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.notification.automation.RuleRecipientResolver.Context;
import com.bms.processing.service.notification.automation.RuleRecipientResolver.Resolved;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * The administrators' notification rules: create, edit, duplicate, switch on and off, delete, preview who would be told, and read
 * the history of what a rule did. Every method needs {@code canManageAutomation}; the check is made here, so it holds whichever
 * screen calls.
 *
 * A rule is checked in full before it can be switched on: its trigger and filters must fit together, it must reach at least one
 * person who can be reached by the channels chosen, an email rule needs an active template whose placeholders have values for the
 * trigger, a template with patient placeholders is refused for outside recipients, and an escalation needs recipients and the app
 * channel. A rule that is switched off may be saved half finished. Switching a rule off, or deleting it, discards the emails it
 * has queued and not yet sent; a change to a rule applies to events from then on, never to ones already handled.
 */
@Service
public class NotificationRuleService {

    /** The editable fields. {@code id} null creates. */
    public record Draft(
            Long id,
            String name,
            String description,
            NotificationTrigger trigger,
            boolean enabled,
            List<String> sites,
            String orderType,
            String vendor,
            Integer approachingHours,
            boolean inApp,
            boolean email,
            Long templateId,
            List<RecipientRef> recipients,
            Integer escalateAfterMinutes,
            List<RecipientRef> escalationRecipients,
            Long expectedVersion,
            // 10202026 what each channel says, independently: the in-app template, and optional words written on the rule itself
            Long inAppTemplateId,
            String emailSubjectOverride,
            String emailBodyOverride,
            String inAppTitleOverride,
            String inAppMessageOverride
    ) {

        /** A rule with no channel-specific content of its own: the email uses its template, the in-app notification keeps the event's text. */
        public Draft(Long id, String name, String description, NotificationTrigger trigger, boolean enabled, List<String> sites, String orderType,
                     String vendor, Integer approachingHours, boolean inApp, boolean email, Long templateId, List<RecipientRef> recipients,
                     Integer escalateAfterMinutes, List<RecipientRef> escalationRecipients, Long expectedVersion) {
            this(id, name, description, trigger, enabled, sites, orderType, vendor, approachingHours, inApp, email, templateId, recipients,
                    escalateAfterMinutes, escalationRecipients, expectedVersion, null, null, null, null, null);
        }
    }

    /** A rule with what the list needs to show about it. */
    public record Row(NotificationRuleEntity rule, List<RecipientRef> recipients, List<RecipientRef> escalation, String templateName, long hits,
                      String inAppTemplateName) {

        public Row(NotificationRuleEntity rule, List<RecipientRef> recipients, List<RecipientRef> escalation, String templateName, long hits) {
            this(rule, recipients, escalation, templateName, hits, null);
        }
    }

    /**
     * What the two channels would say for a draft, with sample data, and what is wrong with either. {@code inAppIsDefault} is true when the
     * rule gives the in-app notification no words of its own, so it keeps the text the event carries.
     */
    public record ContentPreview(String emailSubject, String emailBody, String inAppTitle, String inAppMessage, boolean inAppIsDefault,
                                 List<String> emailProblems, List<String> inAppProblems, List<String> blank) {
    }

    public record Filter(String search, NotificationTrigger trigger, Boolean enabled, Boolean email) {
        public static Filter none() {
            return new Filter(null, null, null, null);
        }
    }

    /** One entry of "who would be told". */
    public record PreviewLine(RecipientKind kind, String text, List<String> people, boolean problem) {
    }

    public record Preview(List<PreviewLine> lines, int people, int outside, List<String> problems) {
    }

    /** One time the rule acted. */
    public record History(Long notificationId, Instant at, boolean escalated, int unreached, String notificationState) {
    }

    public record Delivery(long queued, long sent, long failed, long discarded) {
    }

    static final int MAX_NAME = 100;
    private static final Set<String> ORDER_TYPES = java.util.Arrays.stream(OrderType.values()).map(Enum::name).collect(Collectors.toSet());
    private static final Set<String> VENDORS = java.util.Arrays.stream(Vendor.values()).map(Enum::name).collect(Collectors.toSet());

    private final NotificationRuleRepository rules;
    private final RecipientRefRepository refs;
    private final NotificationTemplateRepository templates;
    private final RecipientGroupRepository groups;
    private final AppUserRepository users;
    private final SiteRepository sites;
    private final EmailOutboxRepository outbox;
    private final RuleHitRepository hits;
    private final NotificationRepository notifications;
    private final RuleRecipientResolver resolver;
    private final AutomationRuleEngine engine;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public NotificationRuleService(
            NotificationRuleRepository rules,
            RecipientRefRepository refs,
            NotificationTemplateRepository templates,
            RecipientGroupRepository groups,
            AppUserRepository users,
            SiteRepository sites,
            EmailOutboxRepository outbox,
            RuleHitRepository hits,
            NotificationRepository notifications,
            RuleRecipientResolver resolver,
            AutomationRuleEngine engine,
            AuditEventService audit,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.rules = rules;
        this.refs = refs;
        this.templates = templates;
        this.groups = groups;
        this.users = users;
        this.sites = sites;
        this.outbox = outbox;
        this.hits = hits;
        this.notifications = notifications;
        this.resolver = resolver;
        this.engine = engine;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<Row> list(Filter filter) {
        Map<Long, String> templateNames = templates.findAll().stream().collect(Collectors.toMap(NotificationTemplateEntity::getId, NotificationTemplateEntity::getName));
        String search = filter.search() == null ? "" : filter.search().trim().toLowerCase(Locale.ROOT);
        List<NotificationRuleEntity> all = rules.findAllByOrderByNameAsc().stream()
                .filter(r -> filter.trigger() == null || r.getTrigger() == filter.trigger())
                .filter(r -> filter.enabled() == null || r.isEnabled() == filter.enabled())
                .filter(r -> filter.email() == null || r.isDeliverEmail() == filter.email())
                .filter(r -> search.isEmpty() || r.getName().toLowerCase(Locale.ROOT).contains(search)
                        || (r.getDescription() != null && r.getDescription().toLowerCase(Locale.ROOT).contains(search))
                        || r.getTrigger().label().toLowerCase(Locale.ROOT).contains(search))
                .toList();
        Map<Long, List<RecipientRefEntity>> recipients = refs.findByOwnerTypeAndOwnerIdIn(Owner.RULE, all.stream().map(NotificationRuleEntity::getId).toList())
                .stream().collect(Collectors.groupingBy(RecipientRefEntity::getOwnerId));
        Map<Long, List<RecipientRefEntity>> escalations = refs.findByOwnerTypeAndOwnerIdIn(Owner.ESCALATION, all.stream().map(NotificationRuleEntity::getId).toList())
                .stream().collect(Collectors.groupingBy(RecipientRefEntity::getOwnerId));

        return all.stream().map(r -> new Row(r, convert(recipients.get(r.getId())), convert(escalations.get(r.getId())),
                r.getTemplateId() == null ? null : templateNames.get(r.getTemplateId()), hits.countByRuleId(r.getId()),
                r.getInAppTemplateId() == null ? null : templateNames.get(r.getInAppTemplateId()))).toList();
    }

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Optional<Row> get(Long id) {
        return rules.findById(id).map(r -> new Row(r, convert(refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.RULE, id)),
                convert(refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.ESCALATION, id)),
                r.getTemplateId() == null ? null : templates.findById(r.getTemplateId()).map(NotificationTemplateEntity::getName).orElse(null),
                hits.countByRuleId(id),
                r.getInAppTemplateId() == null ? null : templates.findById(r.getInAppTemplateId()).map(NotificationTemplateEntity::getName).orElse(null)));
    }

    /** The draft that describes a saved rule, for the editor. */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Optional<Draft> draftOf(Long id) {
        return get(id).map(row -> toDraft(row));
    }

    /** The site names a rule can be limited to. */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<String> sites() {
        return sites.findAll().stream().map(SiteEntity::getFacilityName).filter(java.util.Objects::nonNull).map(String::trim)
                .filter(s -> !s.isEmpty() && !s.contains(NotificationRuleEntity.SITE_SEPARATOR)).distinct().sorted(String.CASE_INSENSITIVE_ORDER).toList();
    }

    /** The recent times the rule acted, newest first. */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<History> history(Long ruleId, int limit) {
        List<RuleHitEntity> recent = hits.findByRuleIdOrderByMatchedAtDesc(ruleId, PageRequest.of(0, Math.max(1, Math.min(limit, 200))));
        Map<Long, NotificationEntity> byId = notifications.findAllById(recent.stream().map(RuleHitEntity::getNotificationId).toList()).stream()
                .collect(Collectors.toMap(NotificationEntity::getId, Function.identity()));

        return recent.stream().map(h -> new History(h.getNotificationId(), h.getMatchedAt(), h.getEscalatedAt() != null, h.getUnreachedCount(),
                byId.get(h.getNotificationId()) == null ? "" : byId.get(h.getNotificationId()).getState().name())).toList();
    }

    /** What happened to the emails a rule queued. */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Delivery delivery(Long ruleId) {
        return new Delivery(outbox.countByRuleIdAndStatus(ruleId, EmailOutboxStatus.PENDING) + outbox.countByRuleIdAndStatus(ruleId, EmailOutboxStatus.SENDING),
                outbox.countByRuleIdAndStatus(ruleId, EmailOutboxStatus.SENT), outbox.countByRuleIdAndStatus(ruleId, EmailOutboxStatus.FAILED),
                outbox.countByRuleIdAndStatus(ruleId, EmailOutboxStatus.DISCARDED));
    }

    /** The queued and sent emails of a rule, newest first, without their addresses or text: when, status, attempts, error type. */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<EmailOutboxEntity> emails(Long ruleId, int limit) {
        return outbox.findByRuleIdOrderByCreatedAtDesc(ruleId, PageRequest.of(0, Math.max(1, Math.min(limit, 200))));
    }

    // ------------------------------------------------------------------ validation

    /**
     * What is wrong with the draft. With {@code forActivation} the rule must be complete enough to run; without it only the
     * parts that are filled in must make sense, so a half-finished rule can be saved switched off.
     */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<String> validate(Draft d, boolean forActivation) {
        List<String> problems = new ArrayList<>();
        String name = d.name() == null ? "" : d.name().trim();

        if (name.isEmpty()) {
            problems.add("Give the rule a name.");
        } else if (name.length() > MAX_NAME) {
            problems.add("The name is longer than " + MAX_NAME + " characters.");
        } else {
            rules.findByNameIgnoreCase(name).filter(r -> !r.getId().equals(d.id()))
                    .ifPresent(r -> problems.add("Another rule is already called \"" + name + "\"."));
        }

        if (d.description() != null && d.description().length() > 500) {
            problems.add("The description is longer than 500 characters.");
        }

        if (d.trigger() == null) {
            problems.add("Choose what causes the notification.");

            return problems;
        }

        conditionProblems(d, problems);

        List<RecipientRef> recipients = RecipientValidation.distinct(d.recipients());
        problems.addAll(RecipientValidation.problems(recipients, users, groups, true));

        boolean external = hasExternal(recipients);

        if (forActivation) {
            if (!d.inApp() && !d.email()) {
                problems.add("Choose how to deliver it: in the app, by email, or both.");
            }

            if (recipients.isEmpty()) {
                problems.add("Choose who receives it.");
            }

            if (external && !d.email()) {
                problems.add("Outside recipients can only be reached by email. Turn on email, or remove them.");
            }

            if (d.trigger() == NotificationTrigger.SLA_APPROACHING && d.approachingHours() == null) {
                problems.add("Say how many operating hours before the deadline to warn.");
            }

            if (!recipients.isEmpty()) {
                Preview preview = preview(d);
                preview.problems().forEach(p -> problems.add(p));
            }
        }

        if (d.email()) {
            templateProblems(d, external, forActivation, problems);
        }

        if (d.inApp()) {
            inAppContentProblems(d, forActivation, problems);
        }

        escalationProblems(d, forActivation, problems);

        return problems.stream().distinct().toList();
    }

    private void conditionProblems(Draft d, List<String> problems) {
        Set<RuleCondition> allowed = d.trigger().conditions();

        if (d.sites() != null && !d.sites().isEmpty()) {
            if (!allowed.contains(RuleCondition.SITE)) {
                problems.add("\"" + d.trigger().label() + "\" cannot be limited to sites.");
            } else {
                Set<String> known = sites.findAll().stream().map(SiteEntity::getFacilityName).filter(java.util.Objects::nonNull)
                        .map(s -> s.trim().toLowerCase(Locale.ROOT)).collect(Collectors.toSet());

                for (String site : d.sites()) {
                    if (site == null || !known.contains(site.trim().toLowerCase(Locale.ROOT))) {
                        problems.add("\"" + site + "\" is not a known site.");
                    } else if (site.contains(NotificationRuleEntity.SITE_SEPARATOR)) {
                        problems.add("A site name cannot contain \"|\".");
                    }
                }
            }
        }

        if (d.orderType() != null && !d.orderType().isBlank()) {
            if (!allowed.contains(RuleCondition.ORDER_TYPE)) {
                problems.add("\"" + d.trigger().label() + "\" cannot be limited to an order type.");
            } else if (!ORDER_TYPES.contains(d.orderType().trim().toUpperCase(Locale.ROOT))) {
                problems.add("The order type must be CD or Links.");
            }
        }

        if (d.vendor() != null && !d.vendor().isBlank()) {
            if (!allowed.contains(RuleCondition.VENDOR)) {
                problems.add("\"" + d.trigger().label() + "\" cannot be limited to a vendor.");
            } else if (!VENDORS.contains(d.vendor().trim().toUpperCase(Locale.ROOT))) {
                problems.add("The vendor must be IMEKA, DURAMAP or NEUROREADER.");
            }
        }

        if (d.approachingHours() != null) {
            if (!allowed.contains(RuleCondition.APPROACHING_HOURS)) {
                problems.add("\"" + d.trigger().label() + "\" has no warning time.");
            } else if (d.approachingHours() < 1 || d.approachingHours() > 29) {
                problems.add("The warning time must be between 1 and 29 operating hours.");
            }
        }
    }

    private void templateProblems(Draft d, boolean external, boolean forActivation, List<String> problems) {
        boolean hasSubjectWords = !isBlank(d.emailSubjectOverride());
        boolean hasBodyWords = !isBlank(d.emailBodyOverride());

        if (d.templateId() == null && !(hasSubjectWords && hasBodyWords)) {
            if (forActivation) {
                problems.add("Choose the email template to send, or write both the subject and the message for this rule.");
            }
        }

        // words written on the rule are held to the same rules as a template: known placeholders, no HTML, no patient data in a subject
        if (hasSubjectWords) {
            TemplateRenderer.problems(d.emailSubjectOverride(), true, engine.phiInEmailEnabled()).forEach(p -> problems.add("This rule's email subject: " + p));
            variableProblems(d, TemplateRenderer.used(d.emailSubjectOverride()), external, "This rule's email subject", problems);
        }

        if (hasBodyWords) {
            TemplateRenderer.problems(d.emailBodyOverride(), false, engine.phiInEmailEnabled()).forEach(p -> problems.add("This rule's email message: " + p));
            variableProblems(d, TemplateRenderer.used(d.emailBodyOverride()), external, "This rule's email message", problems);
        }

        if (d.templateId() == null) {
            return;
        }

        Optional<NotificationTemplateEntity> template = templates.findById(d.templateId());

        if (template.isEmpty()) {
            problems.add("The email template you chose no longer exists.");

            return;
        }

        NotificationTemplateEntity t = template.get();

        if (t.getChannel() != TemplateChannel.EMAIL) {
            problems.add("\"" + t.getName() + "\" is an in-app template. Choose an email template for the email.");

            return;
        }

        if (forActivation && !t.isActive()) {
            problems.add("The email template \"" + t.getName() + "\" is switched off.");
        }

        // a part the rule writes itself replaces that part of the template, so the template's own wording is not checked for it
        Set<TemplateVariable> used = new LinkedHashSet<>();

        if (!hasSubjectWords) {
            used.addAll(TemplateRenderer.used(t.getSubject()));
        }

        if (!hasBodyWords) {
            used.addAll(TemplateRenderer.used(t.getBody()));
        }

        variableProblems(d, used, external, "The template", problems);
    }

    private static void variableProblems(Draft d, Set<TemplateVariable> used, boolean external, String who, List<String> problems) {
        for (TemplateVariable v : used) {
            if (!v.availableFor(d.trigger())) {
                problems.add(who + " uses " + v.placeholder() + ", which has no value for \"" + d.trigger().label() + "\". Choose another placeholder.");
            }

            if (v.phi() && external) {
                problems.add(who + " uses " + v.placeholder() + " (patient information), which cannot be sent to outside recipients.");
            }
        }
    }

    /** The in-app notification's content is optional: without it the notification keeps the text the event carries. */
    private void inAppContentProblems(Draft d, boolean forActivation, List<String> problems) {
        boolean hasTitle = !isBlank(d.inAppTitleOverride());
        boolean hasMessage = !isBlank(d.inAppMessageOverride());

        if (hasTitle) {
            TemplateRenderer.inAppProblems(d.inAppTitleOverride(), true).forEach(p -> problems.add("This rule's notification title: " + p));
            variableProblems(d, TemplateRenderer.used(d.inAppTitleOverride()), false, "This rule's notification title", problems);
        }

        if (hasMessage) {
            TemplateRenderer.inAppProblems(d.inAppMessageOverride(), false).forEach(p -> problems.add("This rule's notification message: " + p));
            variableProblems(d, TemplateRenderer.used(d.inAppMessageOverride()), false, "This rule's notification message", problems);
        }

        if (d.inAppTemplateId() == null) {
            return;
        }

        Optional<NotificationTemplateEntity> template = templates.findById(d.inAppTemplateId());

        if (template.isEmpty()) {
            problems.add("The in-app template you chose no longer exists.");

            return;
        }

        NotificationTemplateEntity t = template.get();

        if (t.getChannel() != TemplateChannel.IN_APP) {
            problems.add("\"" + t.getName() + "\" is an email template. Choose an in-app template for the notification.");

            return;
        }

        if (forActivation && !t.isActive()) {
            problems.add("The in-app template \"" + t.getName() + "\" is switched off.");
        }

        Set<TemplateVariable> used = new LinkedHashSet<>();

        if (!hasTitle) {
            used.addAll(TemplateRenderer.used(t.getSubject()));
        }

        if (!hasMessage) {
            used.addAll(TemplateRenderer.used(t.getBody()));
        }

        variableProblems(d, used, false, "The in-app template", problems);
    }

    private static boolean isBlank(String text) {
        return text == null || text.isBlank();
    }

    private static String blankToNull(String text) {
        return isBlank(text) ? null : text.strip();
    }

    private void escalationProblems(Draft d, boolean forActivation, List<String> problems) {
        List<RecipientRef> escalation = RecipientValidation.distinct(d.escalationRecipients());

        if (d.escalateAfterMinutes() == null) {
            if (!escalation.isEmpty() && forActivation) {
                problems.add("Say after how many minutes the escalation should happen, or remove its recipients.");
            }

            return;
        }

        if (d.escalateAfterMinutes() < 5 || d.escalateAfterMinutes() > 10080) {
            problems.add("Escalate after between 5 minutes and 7 days.");
        }

        if (!d.inApp()) {
            problems.add("An escalation waits for someone to acknowledge the notification in the app, so the app channel must be on.");
        }

        if (escalation.isEmpty()) {
            problems.add("Choose who to escalate to.");
        } else {
            problems.addAll(RecipientValidation.problems(escalation, users, groups, true));
        }

        if (hasExternal(escalation) && !d.email()) {
            problems.add("Outside escalation recipients can only be reached by email. Turn on email, or remove them.");
        }
    }

    private boolean hasExternal(List<RecipientRef> recipients) {
        for (RecipientRef ref : recipients) {
            if (ref.kind().isExternal()) {
                return true;
            }

            if (ref.kind() == RecipientKind.GROUP) {
                try {
                    boolean inGroup = refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.GROUP, Long.valueOf(ref.value())).stream()
                            .anyMatch(m -> m.getKind().isExternal());

                    if (inGroup) {
                        return true;
                    }
                } catch (NumberFormatException ignored) {
                    // reported by the recipient checks
                }
            }
        }

        return false;
    }

    // ------------------------------------------------------------------ content preview (10202026)

    /**
     * What the email and the in-app notification of this draft would say, with sample data (never a real patient), and what is wrong with
     * either. The two are built independently: the email from its template and words, the notification from its own.
     */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public ContentPreview previewContent(Draft d) {
        NotificationRuleEntity words = new NotificationRuleEntity();
        words.setEmailSubjectOverride(blankToNull(d.emailSubjectOverride()));
        words.setEmailBodyOverride(blankToNull(d.emailBodyOverride()));
        words.setInAppTitleOverride(blankToNull(d.inAppTitleOverride()));
        words.setInAppMessageOverride(blankToNull(d.inAppMessageOverride()));

        RuleContent.Email email = RuleContent.email(words, d.templateId() == null ? null : templates.findById(d.templateId()).orElse(null));
        RuleContent.InApp inApp = RuleContent.inApp(words, d.inAppTemplateId() == null ? null : templates.findById(d.inAppTemplateId()).orElse(null));

        java.util.Map<TemplateVariable, String> emailValues = new java.util.EnumMap<>(TemplateVariable.class);
        java.util.Map<TemplateVariable, String> appValues = new java.util.EnumMap<>(TemplateVariable.class);
        List<String> blank = new ArrayList<>();

        for (TemplateVariable v : TemplateVariable.values()) {
            boolean available = d.trigger() == null || v.availableFor(d.trigger());

            String sample = v == TemplateVariable.EVENT && d.trigger() != null ? d.trigger().label() : v.sample();

            if (available && !(v.phi() && !engine.phiInEmailEnabled())) {
                emailValues.put(v, sample);
            }

            if (available && v.allowedInApp()) {
                appValues.put(v, sample);
            }
        }

        Set<TemplateVariable> used = new LinkedHashSet<>(TemplateRenderer.used(email.subject()));
        used.addAll(TemplateRenderer.used(email.body()));
        used.stream().filter(v -> !emailValues.containsKey(v)).forEach(v -> blank.add(v.placeholder()));

        if (!inApp.isEmpty()) {
            Set<TemplateVariable> appUsed = new LinkedHashSet<>(TemplateRenderer.used(inApp.title()));
            appUsed.addAll(TemplateRenderer.used(inApp.message()));
            appUsed.stream().filter(v -> v.allowedInApp() && !appValues.containsKey(v)).forEach(v -> blank.add(v.placeholder()));
        }

        List<String> emailProblems = new ArrayList<>();
        List<String> appProblems = new ArrayList<>();

        if (d.email()) {
            emailProblems.addAll(TemplateRenderer.problems(email.subject(), true, engine.phiInEmailEnabled()));
            emailProblems.addAll(TemplateRenderer.problems(email.body(), false, engine.phiInEmailEnabled()));
        }

        if (d.inApp() && !inApp.isEmpty()) {
            if (inApp.title() != null) {
                appProblems.addAll(TemplateRenderer.inAppProblems(inApp.title(), true));
            }

            if (inApp.message() != null) {
                appProblems.addAll(TemplateRenderer.inAppProblems(inApp.message(), false));
            }
        }

        return new ContentPreview(
                TemplateRenderer.render(email.subject(), emailValues, true),
                TemplateRenderer.render(email.body(), emailValues, false),
                inApp.title() == null ? null : TemplateRenderer.renderInApp(inApp.title(), appValues, true),
                inApp.message() == null ? null : TemplateRenderer.renderInApp(inApp.message(), appValues, false),
                inApp.isEmpty(), emailProblems.stream().distinct().toList(), appProblems.stream().distinct().toList(), blank.stream().distinct().toList());
    }

    // ------------------------------------------------------------------ preview

    /**
     * Exactly who the rule is expected to tell, for the editor's last step. People who are named directly or through roles and groups
     * are listed by name; kinds that depend on the case are described, because they are worked out when the event happens. Anything that
     * cannot be resolved reliably (an empty group, a name that is no longer a user) is reported as a problem, never skipped quietly.
     */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Preview preview(Draft d) {
        List<AppUserEntity> everyone = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
        List<PreviewLine> lines = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        Set<String> people = new LinkedHashSet<>();
        Set<String> outside = new LinkedHashSet<>();

        for (RecipientRef ref : RecipientValidation.distinct(d.recipients())) {
            describe(ref, everyone, lines, problems, people, outside);
        }

        if (lines.isEmpty()) {
            problems.add("Nobody is chosen yet.");
        }

        return new Preview(lines, people.size(), outside.size(), problems.stream().distinct().toList());
    }

    private void describe(RecipientRef ref, List<AppUserEntity> everyone, List<PreviewLine> lines, List<String> problems, Set<String> people,
                          Set<String> outside) {
        switch (ref.kind()) {
            case RESPONSIBLE_ORGANIZATION -> {
                long prism = everyone.stream().filter(u -> u.inGroup("PRISM") && RuleRecipientResolver.readsPatientWork(u)).count();
                long bms = everyone.stream().filter(u -> u.inGroup("BMS") && RuleRecipientResolver.readsPatientWork(u)).count();

                // a warning on the line, not a reason to refuse the rule: the event may only ever happen while the other organization owns the case
                lines.add(new PreviewLine(ref.kind(), "Whichever organization is responsible for the case when it happens. Today Prism has " + prism
                        + " and BMS has " + bms + " active people." + (prism == 0 || bms == 0
                        ? " No active person belongs to " + (prism == 0 ? "Prism" : "BMS") + ", so a case they own would reach nobody." : ""),
                        List.of(), prism == 0 || bms == 0));
            }
            case CASE_OPERATOR -> lines.add(new PreviewLine(ref.kind(),
                    "The operator assigned to the case at that moment. Nobody is told if the case has no operator.", List.of(), false));
            case SITE_CONTACTS -> lines.add(new PreviewLine(ref.kind(),
                    "The email contacts recorded for the case's site (outside recipients; email only, no patient information).", List.of(), false));
            case GROUP -> {
                Resolved r = resolver.resolve(List.of(ref), Context.NONE, everyone);
                List<String> names = r.subjects().stream().map(s -> nameOf(s, everyone)).toList();

                people.addAll(r.subjects());
                outside.addAll(r.externalEmails());
                lines.add(new PreviewLine(ref.kind(), "Saved group: " + groupName(ref.value()), join(names, r.externalEmails().size()), !r.problems().isEmpty()));
                problems.addAll(r.problems());
            }
            default -> {
                Resolved r = resolver.resolve(List.of(ref), Context.NONE, everyone);
                List<String> names = r.subjects().stream().map(s -> nameOf(s, everyone)).toList();

                people.addAll(r.subjects());
                outside.addAll(r.externalEmails());
                lines.add(new PreviewLine(ref.kind(), ref.kind().label() + (ref.value() == null ? "" : ": " + shown(ref, everyone)),
                        join(names, 0).isEmpty() ? new ArrayList<>(r.externalEmails()) : join(names, 0), !r.problems().isEmpty()));
                problems.addAll(r.problems());
            }
        }
    }

    private static List<String> join(List<String> names, int outsideCount) {
        List<String> out = new ArrayList<>(names);

        if (outsideCount > 0) {
            out.add(outsideCount + " outside address(es)");
        }

        return out;
    }

    private String shown(RecipientRef ref, List<AppUserEntity> everyone) {
        return ref.kind() == RecipientKind.USER ? nameOf(ref.value(), everyone) : ref.value();
    }

    private String groupName(String id) {
        try {
            return groups.findById(Long.valueOf(id)).map(g -> g.getName()).orElse("(removed)");
        } catch (NumberFormatException ex) {
            return "(invalid)";
        }
    }

    private static String nameOf(String subject, List<AppUserEntity> everyone) {
        return everyone.stream().filter(u -> u.getSubject().equals(subject)).findFirst().map(AppUserEntity::label).orElse("(unknown person)");
    }

    // ------------------------------------------------------------------ writing

    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public NotificationRuleEntity save(Draft d) {
        List<String> problems = validate(d, d.enabled());

        if (!problems.isEmpty()) {
            throw new AutomationValidationException(problems);
        }

        boolean isNew = d.id() == null;
        NotificationRuleEntity r = isNew ? new NotificationRuleEntity()
                : rules.findById(d.id()).orElseThrow(() -> new IllegalArgumentException("That rule no longer exists."));
        boolean wasEnabled = !isNew && r.isEnabled();

        // the editor opened this version of the rule; if someone saved it since, that change must not be overwritten unseen
        if (!isNew && d.expectedVersion() != null && d.expectedVersion() != r.getVersion()) {
            throw new org.springframework.dao.OptimisticLockingFailureException("The rule was changed by someone else.");
        }

        r.setName(d.name().trim());
        r.setDescription(d.description() == null || d.description().isBlank() ? null : d.description().trim());
        r.setTrigger(d.trigger());
        r.setEnabled(d.enabled());
        r.setSiteNames(d.sites() == null || d.sites().isEmpty() ? null : d.sites().stream().map(String::trim).collect(Collectors.joining(NotificationRuleEntity.SITE_SEPARATOR)));
        r.setOrderType(d.orderType() == null || d.orderType().isBlank() ? null : d.orderType().trim().toUpperCase(Locale.ROOT));
        r.setVendor(d.vendor() == null || d.vendor().isBlank() ? null : d.vendor().trim().toUpperCase(Locale.ROOT));
        r.setApproachingHours(d.trigger() == NotificationTrigger.SLA_APPROACHING ? d.approachingHours() : null);
        r.setDeliverInApp(d.inApp());
        r.setDeliverEmail(d.email());
        r.setTemplateId(d.email() ? d.templateId() : null);
        r.setEmailSubjectOverride(d.email() ? blankToNull(d.emailSubjectOverride()) : null);
        r.setEmailBodyOverride(d.email() ? blankToNull(d.emailBodyOverride()) : null);
        r.setInAppTemplateId(d.inApp() ? d.inAppTemplateId() : null);
        r.setInAppTitleOverride(d.inApp() ? blankToNull(d.inAppTitleOverride()) : null);
        r.setInAppMessageOverride(d.inApp() ? blankToNull(d.inAppMessageOverride()) : null);
        r.setEscalateAfterMinutes(d.escalateAfterMinutes());
        r.setUpdatedBy(currentUser.getUsername());
        r.setUpdatedAt(clock.instant());

        if (isNew) {
            r.setCreatedBy(currentUser.getUsername());
            r.setCreatedAt(clock.instant());
        }

        NotificationRuleEntity saved = rules.saveAndFlush(r);
        replace(Owner.RULE, saved.getId(), d.recipients());
        replace(Owner.ESCALATION, saved.getId(), d.escalateAfterMinutes() == null ? List.of() : d.escalationRecipients());

        if (wasEnabled && !saved.isEnabled()) {
            outbox.discardPendingForRule(saved.getId());
        }

        audit.logEvent(null, "NOTIFICATION_RULE_CHANGED", "Notification rule \"" + saved.getName() + "\" " + (isNew ? "created" : "changed")
                + (saved.isEnabled() ? " (on)" : " (off)"), null, null, currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public NotificationRuleEntity setEnabled(Long id, boolean enabled) {
        NotificationRuleEntity r = rules.findById(id).orElseThrow(() -> new IllegalArgumentException("That rule no longer exists."));

        if (enabled) {
            List<String> problems = validate(toDraft(get(id).orElseThrow()), true);

            if (!problems.isEmpty()) {
                throw new AutomationValidationException(problems);
            }
        }

        boolean was = r.isEnabled();

        r.setEnabled(enabled);
        r.setUpdatedBy(currentUser.getUsername());
        r.setUpdatedAt(clock.instant());

        NotificationRuleEntity saved = rules.saveAndFlush(r);

        if (was && !enabled) {
            outbox.discardPendingForRule(id);
        }

        audit.logEvent(null, "NOTIFICATION_RULE_CHANGED", "Notification rule \"" + saved.getName() + "\" switched " + (enabled ? "on" : "off"),
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    /** A copy is created switched off, so nothing starts sending until someone has read it. */
    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public NotificationRuleEntity duplicate(Long id) {
        Row source = get(id).orElseThrow(() -> new IllegalArgumentException("That rule no longer exists."));
        String name = "Copy of " + source.rule().getName();
        int n = 2;

        while (rules.findByNameIgnoreCase(name).isPresent()) {
            name = "Copy " + n++ + " of " + source.rule().getName();
        }

        Draft draft = toDraft(source);
        Draft copy = new Draft(null, name.length() > MAX_NAME ? name.substring(0, MAX_NAME) : name, draft.description(), draft.trigger(), false, draft.sites(),
                draft.orderType(), draft.vendor(), draft.approachingHours(), draft.inApp(), draft.email(), draft.templateId(), draft.recipients(),
                draft.escalateAfterMinutes(), draft.escalationRecipients(), null, draft.inAppTemplateId(), draft.emailSubjectOverride(),
                draft.emailBodyOverride(), draft.inAppTitleOverride(), draft.inAppMessageOverride());

        return save(copy);
    }

    /** Deletes a rule. The emails it queued and has not sent are discarded; the notifications it produced stay as history. */
    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public void delete(Long id) {
        NotificationRuleEntity r = rules.findById(id).orElseThrow(() -> new IllegalArgumentException("That rule no longer exists."));

        outbox.discardPendingForRule(id);
        refs.deleteOf(Owner.RULE, id);
        refs.deleteOf(Owner.ESCALATION, id);
        rules.delete(r);
        audit.logEvent(null, "NOTIFICATION_RULE_CHANGED", "Notification rule \"" + r.getName() + "\" deleted", null, null, currentUser.getUsername(), false);
    }

    // ------------------------------------------------------------------ internals

    private void replace(Owner owner, Long ownerId, List<RecipientRef> entries) {
        refs.deleteOf(owner, ownerId);
        RecipientValidation.distinct(entries).forEach(e -> refs.save(new RecipientRefEntity(owner, ownerId, e.kind(), e.value())));
    }

    private static List<RecipientRef> convert(List<RecipientRefEntity> entities) {
        return entities == null ? List.of() : entities.stream().map(RecipientRef::of).toList();
    }

    static Draft toDraft(Row row) {
        NotificationRuleEntity r = row.rule();

        return new Draft(r.getId(), r.getName(), r.getDescription(), r.getTrigger(), r.isEnabled(), r.sites(), r.getOrderType(), r.getVendor(),
                r.getApproachingHours(), r.isDeliverInApp(), r.isDeliverEmail(), r.getTemplateId(), row.recipients(), r.getEscalateAfterMinutes(),
                row.escalation(), r.getVersion(), r.getInAppTemplateId(), r.getEmailSubjectOverride(), r.getEmailBodyOverride(),
                r.getInAppTitleOverride(), r.getInAppMessageOverride());
    }
}
