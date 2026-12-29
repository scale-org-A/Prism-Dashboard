package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.entity.RuleHitEntity;
import com.bms.processing.model.OwningTeam;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.RuleHitRepository;
import com.bms.processing.service.notification.EmailOutboxService;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.automation.RuleRecipientResolver.Context;
import com.bms.processing.service.notification.automation.RuleRecipientResolver.Resolved;
import com.bms.processing.service.sla.PrismBusinessCalendar;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Applies the administrators' automation rules to a notification that is being published. The notification itself comes from the
 * application (a workflow transition, an issue, an order, a deadline job); this class adds the people and the emails the
 * enabled rules for that event ask for, so one event is one notification however many rules subscribe to it.
 *
 * <ul>
 *   <li>{@link #plan} runs before the notification is stored: which enabled rules match, who they address (resolved now, from the
 *       case, not when the rule was saved) and by which channel.</li>
 *   <li>{@link #apply} runs in the same transaction once the notification exists: it records which rules acted, when, and queues the
 *       emails in the durable outbox with keys that make a repeated event or a restart harmless.</li>
 * </ul>
 *
 * Nobody receives two emails for one notification, whatever the number of rules and groups that name them. An email goes only to
 * an address that is valid, and an outside address only ever receives text without patient information. This component sends
 * nothing itself and holds no secret.
 */
@Component
public class AutomationRuleEngine {

    private static final DateTimeFormatter WHEN = DateTimeFormatter.ofPattern("MMM d, yyyy h:mm a", Locale.US);

    /** One address an email goes to; {@code subject} is the Prism user it belongs to, null for someone outside. */
    public record Target(String address, String subject) {
        public boolean external() {
            return subject == null;
        }
    }

    /** What one matching rule will do for this event. */
    public record Delivery(NotificationRuleEntity rule, Set<String> inApp, List<Target> emails, int unreached) {
    }

    /**
     * The words a rule gives the in-app notification of this event (10202026), already filled in with this event's facts. Present only when
     * a matching rule that delivers in the app has in-app content of its own (a template or its own words); then the one notification of the
     * event carries it instead of the event's generic text. When several rules do, the one with the lowest id wins, so the result never depends
     * on the order the database happened to return them in.
     */
    public record InAppText(Long ruleId, String title, String message) {
    }

    public record Plan(List<Delivery> deliveries, InAppText inAppText) {
        public static final Plan NONE = new Plan(List.of(), null);

        public Plan(List<Delivery> deliveries) {
            this(deliveries, null);
        }

        public boolean isEmpty() {
            return deliveries.isEmpty();
        }

        /** The people the rules add to the bell and the Notifications page. */
        public Set<String> inAppSubjects() {
            Set<String> all = new LinkedHashSet<>();
            deliveries.forEach(d -> all.addAll(d.inApp()));

            return all;
        }

        /** The Prism users a rule will email, so the person is not also sent the generic preference email. */
        public Set<String> emailedSubjects() {
            Set<String> all = new HashSet<>();
            deliveries.forEach(d -> d.emails().stream().filter(t -> !t.external()).forEach(t -> all.add(t.subject())));

            return all;
        }

        /** True when the rules will do something for this event (tell someone in the app or by email). */
        public boolean hasRecipients() {
            return deliveries.stream().anyMatch(d -> !d.inApp().isEmpty() || !d.emails().isEmpty());
        }
    }

    private final NotificationRuleRepository rules;
    private final RecipientRefRepository refs;
    private final NotificationTemplateRepository templates;
    private final RuleHitRepository hits;
    private final CaseRecordRepository cases;
    private final CaseAssignmentRepository assignments;
    private final RuleRecipientResolver resolver;
    private final EmailOutboxService outbox;
    private final Clock clock;
    private final String baseUrl;
    private final boolean phiInEmail;

    @PersistenceContext
    private EntityManager entityManager;

    public AutomationRuleEngine(
            NotificationRuleRepository rules,
            RecipientRefRepository refs,
            NotificationTemplateRepository templates,
            RuleHitRepository hits,
            CaseRecordRepository cases,
            CaseAssignmentRepository assignments,
            RuleRecipientResolver resolver,
            EmailOutboxService outbox,
            Clock clock,
            @Value("${prism.external-base-url:http://localhost:8081}") String baseUrl,
            @Value("${prism.notifications.phi-in-email-enabled:false}") boolean phiInEmail
    ) {
        this.rules = rules;
        this.refs = refs;
        this.templates = templates;
        this.hits = hits;
        this.cases = cases;
        this.assignments = assignments;
        this.resolver = resolver;
        this.outbox = outbox;
        this.clock = clock;
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        this.phiInEmail = phiInEmail;
    }

    /** Whether this installation allows patient placeholders in email at all. */
    public boolean phiInEmailEnabled() {
        return phiInEmail;
    }

    // ------------------------------------------------------------------ matching

    /** True when the rule's optional filters accept this event. Pure. */
    public static boolean matches(NotificationRuleEntity rule, NotificationRequest request) {
        if (!rule.sites().isEmpty()) {
            String site = request.siteName() == null ? "" : request.siteName().trim();

            if (rule.sites().stream().noneMatch(s -> s.equalsIgnoreCase(site))) {
                return false;
            }
        }

        if (rule.getOrderType() != null && !rule.getOrderType().equalsIgnoreCase(String.valueOf(request.attribute(NotificationRequest.ORDER_TYPE)))) {
            return false;
        }

        if (rule.getVendor() != null && !rule.getVendor().equalsIgnoreCase(String.valueOf(request.attribute(NotificationRequest.VENDOR)))) {
            return false;
        }

        if (rule.getTrigger() == NotificationTrigger.SLA_APPROACHING) {
            return rule.getApproachingHours() != null
                    && String.valueOf(rule.getApproachingHours()).equals(request.attribute(NotificationRequest.THRESHOLD_HOURS));
        }

        return true;
    }

    // ------------------------------------------------------------------ plan

    public Plan plan(NotificationRequest request, List<AppUserEntity> users) {
        NotificationTrigger trigger = NotificationTrigger.forCategory(request.category()).orElse(null);

        if (trigger == null) {
            return Plan.NONE;
        }

        List<NotificationRuleEntity> matching = rules.findByTriggerAndEnabledTrueOrderByIdAsc(trigger).stream()
                .filter(r -> matches(r, request)).toList();

        if (matching.isEmpty()) {
            return Plan.NONE;
        }

        Context context = context(request);
        Map<String, AppUserEntity> bySubject = new java.util.HashMap<>();
        users.forEach(u -> bySubject.put(u.getSubject(), u));
        List<Delivery> deliveries = new ArrayList<>();
        InAppText inAppText = null;

        for (NotificationRuleEntity rule : matching) {
            List<RecipientRef> entries = refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.RULE, rule.getId()).stream().map(RecipientRef::of).toList();
            Resolved resolved = resolver.resolve(entries, context, users);
            Set<String> subjects = new LinkedHashSet<>(resolved.subjects());

            if (request.actorUserId() != null) {
                subjects.remove(request.actorUserId()); // the person who did it is not told about their own action
            }

            int unreached = resolved.problems().size();
            List<Target> emails = new ArrayList<>();

            if (rule.isDeliverEmail()) {
                for (String subject : subjects) {
                    String address = bySubject.get(subject) == null ? null : bySubject.get(subject).getEmail();

                    if (RuleRecipientResolver.validAddress(address)) {
                        emails.add(new Target(address.trim(), subject));
                    } else {
                        unreached++;
                    }
                }

                resolved.externalEmails().forEach(address -> emails.add(new Target(address, null)));
            }

            deliveries.add(new Delivery(rule, rule.isDeliverInApp() ? subjects : Set.of(), emails, unreached));

            if (inAppText == null && rule.isDeliverInApp() && !subjects.isEmpty()) {
                inAppText = inAppTextOf(rule, request, context);
            }
        }

        return new Plan(deliveries, inAppText);
    }

    /** The in-app words of one rule for this event, or null when the rule has none (the notification then keeps its generic text). */
    private InAppText inAppTextOf(NotificationRuleEntity rule, NotificationRequest request, Context context) {
        NotificationTemplateEntity template = rule.getInAppTemplateId() == null ? null : templates.findById(rule.getInAppTemplateId()).orElse(null);
        RuleContent.InApp content = RuleContent.inApp(rule, template);

        if (content.isEmpty()) {
            return null;
        }

        CaseRecordEntity caseRecord = request.caseId() == null ? null : cases.findById(request.caseId()).orElse(null);
        // external = true: no patient placeholder ever has a value in a notification, whatever the installation allows in email
        Map<TemplateVariable, String> values = values(rule.getTrigger(), request, caseRecord, context, true);
        String title = content.title() == null ? null : TemplateRenderer.renderInApp(content.title(), values, true);
        String message = content.message() == null ? null : TemplateRenderer.renderInApp(content.message(), values, false);

        // a part that came out empty (every placeholder in it had no value) keeps the event's own text rather than showing a blank
        return new InAppText(rule.getId(), title == null || title.isBlank() ? null : title, message == null || message.isBlank() ? null : message);
    }

    // ------------------------------------------------------------------ apply

    /**
     * Records that the rules acted on the stored notification and queues their emails. Runs in the publisher's transaction, so a
     * notification and its emails exist together or not at all.
     */
    public void apply(Plan plan, NotificationEntity notification, NotificationRequest request) {
        Instant now = clock.instant();
        Set<String> alreadyEmailed = new HashSet<>();
        CaseRecordEntity caseRecord = notification.getCaseRecordId() == null ? null : cases.findById(notification.getCaseRecordId()).orElse(null);
        Context context = context(request);

        for (Delivery d : plan.deliveries()) {
            NotificationRuleEntity rule = d.rule();
            RuleHitEntity hit = new RuleHitEntity();

            hit.setRuleId(rule.getId());
            hit.setNotificationId(notification.getId());
            hit.setMatchedAt(now);
            hit.setUnreachedCount(d.unreached());
            hit.setFacts(factsJson(request));
            hits.save(hit);

            // a bulk update: it must not raise the rule's version, or an administrator saving the rule at that moment would be refused
            entityManager.createQuery("update NotificationRuleEntity r set r.lastTriggeredAt = :at where r.id = :id")
                    .setParameter("at", now).setParameter("id", rule.getId()).executeUpdate();

            if (!d.emails().isEmpty()) {
                queue(d, notification, request, caseRecord, context, alreadyEmailed, "");
            }
        }
    }

    /**
     * Sends a rule's escalation emails for one notification (the people named in the rule's escalation, after nobody
     * acknowledged in time). Returns how many were queued.
     */
    public int queueEscalationEmails(NotificationRuleEntity rule, List<Target> targets, NotificationEntity notification,
                                     NotificationRequest request) {
        if (!rule.isDeliverEmail() || targets.isEmpty()) {
            return 0;
        }

        CaseRecordEntity caseRecord = notification.getCaseRecordId() == null ? null : cases.findById(notification.getCaseRecordId()).orElse(null);

        return queue(new Delivery(rule, Set.of(), targets, 0), notification, request, caseRecord, context(request), new HashSet<>(), "esc:");
    }

    private int queue(Delivery d, NotificationEntity notification, NotificationRequest request, CaseRecordEntity caseRecord,
                      Context context, Set<String> alreadyEmailed, String keyPrefix) {
        NotificationRuleEntity rule = d.rule();
        NotificationTemplateEntity template = rule.getTemplateId() == null ? null : templates.findById(rule.getTemplateId()).orElse(null);
        RuleContent.Email content = RuleContent.email(rule, template);
        NotificationTrigger trigger = rule.getTrigger();
        int queued = 0;

        for (Target target : d.emails()) {
            String address = target.address().trim().toLowerCase(Locale.ROOT);

            if (!alreadyEmailed.add(address)) {
                continue; // another rule already emails this person about this event
            }

            Map<TemplateVariable, String> values = values(trigger, request, caseRecord, context, target.external());
            String subject = TemplateRenderer.render(content.subject(), values, true);
            String body = TemplateRenderer.render(content.body(), values, false);

            if (!keyPrefix.isEmpty()) {
                subject = "[Escalated] " + subject;
            }

            String key = "rule:" + keyPrefix + rule.getId() + ":" + notification.getId() + ":" + hash(address);

            if (outbox.enqueue(List.of(target.address()), List.of(), subject, body, notification.getId(), key, rule.getId()).isPresent()) {
                queued++;
            }
        }

        return queued;
    }

    // ------------------------------------------------------------------ template values

    Map<TemplateVariable, String> values(NotificationTrigger trigger, NotificationRequest request, CaseRecordEntity caseRecord,
                                         Context context, boolean external) {
        Map<TemplateVariable, String> values = new EnumMap<>(TemplateVariable.class);

        values.put(TemplateVariable.EVENT, trigger.label());
        values.put(TemplateVariable.SITE, request.siteName());
        values.put(TemplateVariable.CASE_STATUS, caseRecord == null ? null : words(String.valueOf(caseRecord.getPatientStatus())));
        values.put(TemplateVariable.OPERATOR, operatorName(request.caseId(), context));
        values.put(TemplateVariable.DEADLINE, instant(request.attribute(NotificationRequest.DEADLINE)));
        values.put(TemplateVariable.ISSUE_TYPE, request.attribute(NotificationRequest.ISSUE_TYPE));
        values.put(TemplateVariable.ORDER_TYPE, orderTypeLabel(request.attribute(NotificationRequest.ORDER_TYPE)));
        values.put(TemplateVariable.VENDOR, request.attribute(NotificationRequest.VENDOR));
        values.put(TemplateVariable.WHEN, WHEN.format(clock.instant().atZone(PrismBusinessCalendar.ZONE)));
        // an outside reader gets the sign-in page, never a deeper address
        values.put(TemplateVariable.LINK, external ? baseUrl : baseUrl + "/notifications");

        if (phiInEmail && !external && caseRecord != null) {
            values.put(TemplateVariable.PATIENT_NAME, ((caseRecord.getPatientFirstName() == null ? "" : caseRecord.getPatientFirstName()) + " "
                    + (caseRecord.getPatientLastName() == null ? "" : caseRecord.getPatientLastName())).trim());
            values.put(TemplateVariable.PATIENT_ID, caseRecord.getPatientId());
            String firstName = caseRecord.getPatientFirstName();
            String lastName = caseRecord.getPatientLastName();
            values.put(TemplateVariable.PATIENT_FIRST_INITIAL,
                    firstName == null || firstName.isBlank() ? null : firstName.strip().substring(0, 1).toUpperCase(Locale.ROOT));
            values.put(TemplateVariable.PATIENT_LAST_NAME,
                    lastName == null || lastName.isBlank() ? null : lastName.strip());
        }

        return values;
    }

    private String operatorName(Long caseId, Context context) {
        if (caseId == null || context.operatorUserId() == null) {
            return null;
        }

        return assignments.findByCaseRecordId(caseId).map(CaseAssignmentEntity::getOwnerName).orElse(null);
    }

    static String orderTypeLabel(String name) {
        if (name == null) {
            return null;
        }

        try {
            return com.bms.processing.model.OrderType.valueOf(name).label();
        } catch (IllegalArgumentException ex) {
            return name;
        }
    }

    static String instant(String epochSeconds) {
        if (epochSeconds == null || epochSeconds.isBlank()) {
            return null;
        }

        try {
            return WHEN.format(Instant.ofEpochSecond(Long.parseLong(epochSeconds.trim())).atZone(PrismBusinessCalendar.ZONE));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** A constant name as plain words: ON_HOLD becomes "On hold". */
    public static String words(String enumName) {
        String lower = enumName.replace('_', ' ').toLowerCase(Locale.ROOT);

        return Character.toUpperCase(lower.charAt(0)) + lower.substring(1);
    }

    // ------------------------------------------------------------------ context

    /** The facts about the case that the dynamic recipient kinds and the template read; computed when the event happens. */
    public Context context(NotificationRequest request) {
        if (request.caseId() == null) {
            return new Context(null, request.siteName(), null, null);
        }

        CaseRecordEntity c = cases.findById(request.caseId()).orElse(null);
        OwningTeam team = c == null ? null : OwningTeam.forStatus(c.getPatientStatus()).orElse(null);
        String operator = team == null ? null : assignments.findByCaseRecordId(request.caseId()).filter(a -> a.getTeam() == team)
                .map(CaseAssignmentEntity::getOwnerUserId).orElse(null);

        return new Context(request.caseId(), request.siteName() != null ? request.siteName() : c == null ? null : c.getSiteName(), team, operator);
    }

    private static final com.fasterxml.jackson.databind.ObjectMapper JSON = new com.fasterxml.jackson.databind.ObjectMapper();

    /** The short facts of the event as JSON (generic text only), kept on the hit so an escalation can fill its message the same way. */
    static String factsJson(NotificationRequest request) {
        try {
            return request.attributes().isEmpty() ? null : JSON.writeValueAsString(request.attributes());
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return null;
        }
    }

    static Map<String, String> factsOf(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }

        try {
            return JSON.readValue(json, new com.fasterxml.jackson.core.type.TypeReference<Map<String, String>>() {
            });
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return Map.of();
        }
    }

    static String hash(String value) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
            StringBuilder hex = new StringBuilder();

            for (int i = 0; i < 8; i++) {
                hex.append(String.format("%02x", digest[i]));
            }

            return hex.toString();
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
