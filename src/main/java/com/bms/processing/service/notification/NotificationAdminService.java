package com.bms.processing.service.notification;

import com.bms.processing.entity.EmailOutboxEntity;
import com.bms.processing.entity.EscalationRuleEntity;
import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.model.EmailOutboxStatus;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.EmailOutboxRepository;
import com.bms.processing.repository.EscalationRuleRepository;
import com.bms.processing.repository.NotificationRouteRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Notification routing, escalation rules and the email outbox monitor.
 *
 * <ul>
 *   <li>Routing (who gets what): the existing notification managers (ADMIN in the PRISM group) or a SYSTEM_ADMIN.</li>
 *   <li>Escalation rules: SYSTEM_ADMIN only.</li>
 *   <li>Outbox: managers and SYSTEM_ADMIN may see failures and retry or discard them. Recipient addresses are shown only
 *       there; discarding an email is audited.</li>
 * </ul>
 */
@Service
public class NotificationAdminService {

    static final Set<String> ROLES = Set.of("ADMIN", "USER", "VIEWER", "SYSTEM_ADMIN");
    private static final Pattern GROUP = Pattern.compile("^[A-Z0-9_/-]{1,60}$");

    private final NotificationRouteRepository routes;
    private final EscalationRuleRepository escalationRules;
    private final EmailOutboxRepository outbox;
    private final com.bms.processing.repository.EmailDeliveryAttemptRepository attempts;
    private final AppUserRepository users;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public NotificationAdminService(
            NotificationRouteRepository routes,
            EscalationRuleRepository escalationRules,
            EmailOutboxRepository outbox,
            com.bms.processing.repository.EmailDeliveryAttemptRepository attempts,
            AppUserRepository users,
            AuditEventService audit,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.routes = routes;
        this.escalationRules = escalationRules;
        this.outbox = outbox;
        this.attempts = attempts;
        this.users = users;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ routing

    @PreAuthorize("@access.canManageRouting(authentication)")
    public List<NotificationRouteEntity> routes() {
        return routes.findAllByOrderByCategoryAscIdAsc();
    }

    @Transactional
    @PreAuthorize("@access.canManageRouting(authentication)")
    public NotificationRouteEntity saveRoute(NotificationRouteEntity route) {
        if (route.getCategory() == null || route.getTargetType() == null) {
            throw new IllegalArgumentException("A category and a target are required.");
        }

        route.setTargetValue(validateTarget(route.getTargetType(), route.getTargetValue()));
        // "any severity" is INFO, the lowest level; the column does not accept null
        route.setMinSeverity(route.getMinSeverity() == null ? NotificationSeverity.INFO : route.getMinSeverity());
        route.setSiteName(route.getSiteName() == null || route.getSiteName().isBlank() ? null : route.getSiteName().trim());

        NotificationRouteEntity saved = routes.save(route);
        audit.logEvent(null, "CONFIG_CHANGED", "Notification routing for " + saved.getCategory() + " changed", null, null,
                currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canManageRouting(authentication)")
    public void deleteRoute(Long id) {
        routes.deleteById(id);
        audit.logEvent(null, "CONFIG_CHANGED", "A notification route was removed", null, null, currentUser.getUsername(), false);
    }

    // ------------------------------------------------------------------ escalation rules

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<EscalationRuleEntity> escalationRules() {
        return escalationRules.findAllByOrderByCategoryAscAfterMinutesAsc();
    }

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public EscalationRuleEntity saveEscalationRule(EscalationRuleEntity rule) {
        if (rule.getName() == null || rule.getName().isBlank()) {
            throw new IllegalArgumentException("A name is required.");
        }

        if (rule.getCategory() == null || rule.getMinSeverity() == null || rule.getChannel() == null || rule.getTargetType() == null) {
            throw new IllegalArgumentException("Category, severity, channel and target are required.");
        }

        if (rule.getAfterMinutes() < 1 || rule.getAfterMinutes() > 60 * 24 * 7) {
            throw new IllegalArgumentException("Escalate after between 1 minute and 7 days.");
        }

        rule.setName(rule.getName().trim());
        rule.setTargetValue(validateTarget(rule.getTargetType(), rule.getTargetValue()));

        EscalationRuleEntity saved = escalationRules.save(rule);
        audit.logEvent(null, "CONFIG_CHANGED", "Escalation rule '" + saved.getName() + "' saved", null, null, currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public void deleteEscalationRule(Long id) {
        escalationRules.deleteById(id);
        audit.logEvent(null, "CONFIG_CHANGED", "An escalation rule was removed", null, null, currentUser.getUsername(), false);
    }

    private String validateTarget(RouteTargetType type, String value) {
        String v = value == null ? "" : value.trim();

        switch (type) {
            case ROLE -> {
                String role = v.toUpperCase(Locale.ROOT);

                if (!ROLES.contains(role)) {
                    throw new IllegalArgumentException("Role must be one of " + String.join(", ", ROLES) + ".");
                }

                return role;
            }
            case GROUP -> {
                String group = v.toUpperCase(Locale.ROOT);

                if (!GROUP.matcher(group).matches()) {
                    throw new IllegalArgumentException("A group name (letters, digits, - _ /) is required.");
                }

                return group;
            }
            case USER -> {
                if (v.isEmpty() || users.findBySubject(v).isEmpty()) {
                    throw new IllegalArgumentException("That person is not a known user.");
                }

                return v;
            }
            default -> {
                return null; // CASE_OWNER and TASK_ASSIGNEE take no value
            }
        }
    }

    // ------------------------------------------------------------------ outbox

    @PreAuthorize("@access.canManageRouting(authentication)")
    public Map<EmailOutboxStatus, Long> outboxCounts() {
        Map<EmailOutboxStatus, Long> counts = new java.util.EnumMap<>(EmailOutboxStatus.class);

        for (EmailOutboxStatus s : EmailOutboxStatus.values()) {
            counts.put(s, outbox.countByStatus(s));
        }

        return counts;
    }

    @PreAuthorize("@access.canManageRouting(authentication)")
    public List<EmailOutboxEntity> outbox(EmailOutboxStatus status, int limit) {
        return outbox.findByStatusOrderByCreatedAtDesc(status, PageRequest.of(0, Math.max(1, Math.min(limit, 500))));
    }

    /** The tries made to send one email: when, how each ended and the exception type of a failure (never an address or the text). */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<com.bms.processing.entity.EmailDeliveryAttemptEntity> attemptsOf(Long outboxId) {
        return attempts.findByOutboxIdOrderByAttemptNoAsc(outboxId);
    }

    /** Puts a FAILED email back in the queue with a fresh set of attempts. */
    @Transactional
    @PreAuthorize("@access.canManageRouting(authentication)")
    public void retry(Long id) {
        EmailOutboxEntity row = outbox.findById(id).orElseThrow(() -> new IllegalArgumentException("Email not found."));

        if (row.getStatus() != EmailOutboxStatus.FAILED) {
            throw new IllegalArgumentException("Only an email that failed can be retried.");
        }

        row.setStatus(EmailOutboxStatus.PENDING);
        row.setAttempts(0);
        row.setNextAttemptAt(clock.instant());
        audit.logEvent(null, "EMAIL_OUTBOX_RETRY", "Email #" + id + " queued for another try", null, null, currentUser.getUsername(), false);
    }

    @Transactional
    @PreAuthorize("@access.canManageRouting(authentication)")
    public void discard(Long id) {
        EmailOutboxEntity row = outbox.findById(id).orElseThrow(() -> new IllegalArgumentException("Email not found."));

        if (row.getStatus() == EmailOutboxStatus.SENT || row.getStatus() == EmailOutboxStatus.DISCARDED) {
            throw new IllegalArgumentException("That email is already " + row.getStatus().name().toLowerCase(Locale.ROOT) + ".");
        }

        row.setStatus(EmailOutboxStatus.DISCARDED);
        audit.logEvent(null, "EMAIL_OUTBOX_DISCARDED", "Email #" + id + " discarded", null, null, currentUser.getUsername(), false);
    }
}
