package com.bms.processing.service.health;

import com.bms.processing.entity.HealthCheckResultEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.health.HealthAggregator.Entry;
import com.bms.processing.service.health.HealthAggregator.Node;
import com.bms.processing.service.health.HealthCheckRunner.Measured;
import com.bms.processing.service.health.HealthMonitorService.Round;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/**
 * What a system administrator sees and does about system health: the hierarchy and its counts, a component's history, an
 * immediate re-check, and the configuration of what is monitored. SYSTEM_ADMIN only, checked here and not just in the UI.
 * Health reveals infrastructure detail, so even ADMIN does not get it.
 */
@Service
public class SystemHealthService {

    public static final String ORGANIZATION = "Organization";

    /** @param counts how many MONITORED components are in each effective state; unmonitored ones are counted separately */
    public record Overview(Node root, Map<HealthStatus, Long> counts, int unmonitored, Instant generatedAt) {
    }

    public record Update(boolean enabled, HealthCriticality criticality, int intervalSeconds, String systemName, String siteName, int notifyAfterFailures) {
    }

    private final HealthComponentRepository components;
    private final HealthCheckResultRepository results;
    private final HealthMonitorService monitor;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public SystemHealthService(
            HealthComponentRepository components,
            HealthCheckResultRepository results,
            HealthMonitorService monitor,
            AuditEventService audit,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.components = components;
        this.results = results;
        this.monitor = monitor;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public Overview overview() {
        Instant now = clock.instant();
        List<Entry> entries = components.findAllByOrderBySystemNameAscDisplayNameAsc().stream()
                .map(c -> new Entry(c, HealthStateCalculator.effective(c, now))).toList();

        Map<HealthStatus, Long> counts = new EnumMap<>(HealthStatus.class);

        for (HealthStatus s : HealthStatus.values()) {
            counts.put(s, 0L);
        }

        int unmonitored = 0;

        for (Entry e : entries) {
            if (e.state().monitored()) {
                counts.merge(e.state().status(), 1L, Long::sum);
            } else {
                unmonitored++;
            }
        }

        return new Overview(HealthAggregator.build(ORGANIZATION, entries), counts, unmonitored, now);
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<HealthCheckResultEntity> history(Long componentId, int limit) {
        return results.findByComponentIdOrderByCheckedAtDesc(componentId, PageRequest.of(0, Math.max(1, Math.min(limit, 500))));
    }

    /** Checks one component now. The component must be monitored: nothing external is contacted for an unmonitored one. */
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public Measured recheck(Long componentId) {
        HealthComponentEntity c = components.findById(componentId).orElseThrow(() -> new IllegalArgumentException("Component not found."));

        if (!c.isEnabled()) {
            throw new IllegalArgumentException("Turn monitoring on for this component before checking it.");
        }

        return monitor.check(componentId).orElseThrow(() -> new IllegalArgumentException("The component is no longer monitored."));
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public Round recheckAll() {
        int checked = 0;
        int problems = 0;

        for (HealthComponentEntity c : components.findByEnabledTrueOrderByIdAsc()) {
            Measured m = monitor.check(c.getId()).orElse(null);

            if (m != null) {
                checked++;

                if (m.status().isProblem()) {
                    problems++;
                }
            }
        }

        return new Round(checked, problems);
    }

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public HealthComponentEntity update(Long componentId, Update update) {
        HealthComponentEntity c = components.findById(componentId).orElseThrow(() -> new IllegalArgumentException("Component not found."));

        if (update.criticality() == null) {
            throw new IllegalArgumentException("A criticality is required.");
        }

        if (update.intervalSeconds() < 15 || update.intervalSeconds() > 86_400) {
            throw new IllegalArgumentException("Check every between 15 seconds and 24 hours.");
        }

        if (update.notifyAfterFailures() < 1 || update.notifyAfterFailures() > 20) {
            throw new IllegalArgumentException("Tell people after between 1 and 20 failed checks.");
        }

        String system = update.systemName() == null ? "" : update.systemName().trim();

        if (system.isEmpty() || system.length() > 100) {
            throw new IllegalArgumentException("A system name of up to 100 characters is required.");
        }

        String site = update.siteName() == null || update.siteName().isBlank() ? null : update.siteName().trim();

        if (site != null && site.length() > 255) {
            throw new IllegalArgumentException("The site name is too long.");
        }

        boolean wasEnabled = c.isEnabled();

        c.setEnabled(update.enabled());
        c.setCriticality(update.criticality());
        c.setIntervalSeconds(update.intervalSeconds());
        c.setSystemName(system);
        c.setSiteName(site);
        c.setNotifyAfterFailures(update.notifyAfterFailures());

        if (wasEnabled && !update.enabled()) {
            // stopping monitoring ends any open incident quietly: nobody should be told "recovered" about a component nobody watches
            c.setIncidentOpen(false);
            c.setConsecutiveFailures(0);
        }

        components.save(c);
        audit.logEvent(null, "CONFIG_CHANGED",
                "Health monitoring of '" + c.getDisplayName() + "' changed (" + (c.isEnabled() ? "on" : "off") + ", " + c.getCriticality()
                        + ", every " + c.getIntervalSeconds() + " s)", null, null, currentUser.getUsername(), false);

        return c;
    }
}
