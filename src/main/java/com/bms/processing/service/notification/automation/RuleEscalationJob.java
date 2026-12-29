package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.entity.RuleHitEntity;
import com.bms.processing.entity.UserNotificationEntity;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.RuleHitRepository;
import com.bms.processing.repository.UserNotificationRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.notification.NotificationPublisher;
import com.bms.processing.service.notification.NotificationRequest;
import com.bms.processing.service.notification.automation.AutomationRuleEngine.Target;
import com.bms.processing.service.notification.automation.RuleRecipientResolver.Resolved;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/**
 * Carries out the "if nobody acknowledges it in time, also tell ..." part of a rule. For every notification a rule acted on whose
 * rule waits N minutes, it checks, once the wait is over, that the notification still applies (it is not resolved) and that nobody has
 * acknowledged it, and then adds the escalation recipients: in the app, and by email if the rule sends email.
 *
 * Each notification is escalated at most once per rule: the record is claimed with a conditional update before anything is sent, so two
 * instances or a restart cannot escalate twice. Only notifications of the last seven days are looked at, so a rule created later never
 * floods people with old items. Rule escalations are marked in the app as escalated to the person, like the built-in ones.
 */
@Component
public class RuleEscalationJob {

    public static final String JOB_NAME = "rule-escalation";
    static final Duration LOOKBACK = Duration.ofDays(7);
    private static final Logger log = LoggerFactory.getLogger(RuleEscalationJob.class);

    private final RuleHitRepository hits;
    private final NotificationRuleRepository rules;
    private final RecipientRefRepository refs;
    private final NotificationRepository notifications;
    private final UserNotificationRepository userNotifications;
    private final AppUserRepository users;
    private final RuleRecipientResolver resolver;
    private final AutomationRuleEngine engine;
    private final NotificationPublisher publisher;
    private final JobRunRecorder recorder;
    private final TransactionTemplate transaction;
    private final Clock clock;

    @PersistenceContext
    private EntityManager entityManager;

    public RuleEscalationJob(
            RuleHitRepository hits,
            NotificationRuleRepository rules,
            RecipientRefRepository refs,
            NotificationRepository notifications,
            UserNotificationRepository userNotifications,
            AppUserRepository users,
            RuleRecipientResolver resolver,
            AutomationRuleEngine engine,
            NotificationPublisher publisher,
            JobRunRecorder recorder,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.hits = hits;
        this.rules = rules;
        this.refs = refs;
        this.notifications = notifications;
        this.userNotifications = userNotifications;
        this.users = users;
        this.resolver = resolver;
        this.engine = engine;
        this.publisher = publisher;
        this.recorder = recorder;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofMinutes(2));
    }

    @Scheduled(fixedDelay = 60, initialDelay = 100, timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> runOnce() + " rule escalations");
    }

    /** @return how many notifications were escalated */
    public int runOnce() {
        Instant now = clock.instant();
        int done = 0;

        for (RuleHitEntity hit : hits.openSince(now.minus(LOOKBACK))) {
            NotificationRuleEntity rule = rules.findById(hit.getRuleId()).orElse(null);

            if (rule == null || !rule.isEnabled() || rule.getEscalateAfterMinutes() == null
                    || now.isBefore(hit.getMatchedAt().plus(Duration.ofMinutes(rule.getEscalateAfterMinutes())))) {
                continue;
            }

            try {
                if (Boolean.TRUE.equals(transaction.execute(status -> escalate(hit, rule, now)))) {
                    done++;
                }
            } catch (RuntimeException ex) {
                log.warn("A rule escalation failed: {}", ex.getClass().getSimpleName());
            }
        }

        return done;
    }

    private boolean escalate(RuleHitEntity hit, NotificationRuleEntity rule, Instant now) {
        NotificationEntity n = notifications.findById(hit.getNotificationId()).orElse(null);

        if (n == null || n.isResolved()) {
            return false; // the situation has ended: nobody is escalated to about it
        }

        List<UserNotificationEntity> told = userNotifications.findByNotificationId(n.getId());

        if (told.isEmpty() || told.stream().anyMatch(r -> r.getAcknowledgedAt() != null)) {
            return false; // nobody was told in the app, or somebody has already taken it
        }

        // claim it first: whoever changes the row from "not escalated" wins, so it is escalated once
        int claimed = entityManager.createQuery("update RuleHitEntity h set h.escalatedAt = :at where h.id = :id and h.escalatedAt is null")
                .setParameter("at", now).setParameter("id", hit.getId()).executeUpdate();

        if (claimed == 0) {
            return false;
        }

        List<AppUserEntity> everyone = users.findByActiveTrueOrderByDisplayNameAscUsernameAsc();
        NotificationRequest request = requestOf(n, hit);
        List<RecipientRef> entries = refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.ESCALATION, rule.getId()).stream().map(RecipientRef::of).toList();
        Resolved resolved = resolver.resolve(entries, engine.context(request), everyone);

        Set<String> alreadyTold = new LinkedHashSet<>();
        told.forEach(r -> alreadyTold.add(r.getRecipientUserId()));

        Set<String> newcomers = new LinkedHashSet<>(resolved.subjects());
        newcomers.removeAll(alreadyTold);

        if (rule.isDeliverInApp() && !newcomers.isEmpty()) {
            // a negative id marks a rule escalation (the built-in escalations use the id of their own record)
            publisher.addRecipients(n, newcomers, -rule.getId(), true, false);
        }

        List<Target> emails = new ArrayList<>();

        for (String subject : resolved.subjects()) {
            everyone.stream().filter(u -> u.getSubject().equals(subject)).findFirst().map(AppUserEntity::getEmail)
                    .filter(RuleRecipientResolver::validAddress).ifPresent(address -> emails.add(new Target(address.trim(), subject)));
        }

        resolved.externalEmails().forEach(address -> emails.add(new Target(address, null)));
        engine.queueEscalationEmails(rule, emails, n, request);

        return true;
    }

    private static NotificationRequest requestOf(NotificationEntity n, RuleHitEntity hit) {
        NotificationRequest request = NotificationRequest.of(n.getCategory(), n.getSeverity(), n.getDedupeKey()).withCase(n.getCaseRecordId(), n.getSiteName(), null);

        for (Map.Entry<String, String> fact : AutomationRuleEngine.factsOf(hit.getFacts()).entrySet()) {
            request = request.withAttribute(fact.getKey(), fact.getValue());
        }

        return request;
    }
}
