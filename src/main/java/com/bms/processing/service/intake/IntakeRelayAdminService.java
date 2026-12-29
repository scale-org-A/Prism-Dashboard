package com.bms.processing.service.intake;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.IntakeRelayArrivalEntity;
import com.bms.processing.entity.IntakeRelayConfigEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.IntakeRelayArrivalRepository;
import com.bms.processing.repository.IntakeRelayEventRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.JobRunRecorder;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 10202026 What a system administrator can do with the BMS_CACHE study-arrival relay: look at its health, switch it on and off, choose the
 * archive endpoint the one-study lookup uses and the settling window, see what arrived and what could not be looked up, and retry a lookup.
 * System administrators only; every change is audited by who and what, never with identifiers of studies.
 *
 * <p>The first time the relay is switched on its activation time is recorded and never moved: reports older than it are history. Switching it off
 * and on again keeps the original time, so a sender that kept its reports while the relay was off can deliver them afterwards.
 */
@Service
public class IntakeRelayAdminService {

    /** The relay at a glance. */
    public record Status(boolean enabled, Instant activatedAt, Long endpointId, String endpointName, boolean endpointPollerOn, int settleSeconds,
                         int maxLookupAttempts, boolean credentialConfigured, Instant lastEventAt, long eventsLast24Hours, long historicalLast24Hours,
                         long arriving, long settled, long lookupsPending, long lookupsFailed, Instant lastJobRunAt, HealthStatus health, String healthMessage) {
    }

    /** What an administrator may change. */
    public record Settings(boolean enabled, Long endpointId, int settleSeconds, int maxLookupAttempts) {
    }

    public static class InvalidSettingsException extends RuntimeException {
        public InvalidSettingsException(String message) {
            super(message);
        }
    }

    private final IntakeRelayConfigs configs;
    private final DicomDiscoveryEndpointRepository endpoints;
    private final IntakeRelayArrivalRepository arrivals;
    private final IntakeRelayEventRepository events;
    private final IntakeRelayAuth auth;
    private final JobRunRecorder recorder;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;
    private final com.bms.processing.repository.IntakeRelayConfigRepository configRepository;

    public IntakeRelayAdminService(IntakeRelayConfigs configs, DicomDiscoveryEndpointRepository endpoints, IntakeRelayArrivalRepository arrivals,
                                   IntakeRelayEventRepository events, IntakeRelayAuth auth, JobRunRecorder recorder, AuditEventService audit,
                                   CurrentUserService currentUser, Clock clock, com.bms.processing.repository.IntakeRelayConfigRepository configRepository) {
        this.configs = configs;
        this.endpoints = endpoints;
        this.arrivals = arrivals;
        this.events = events;
        this.auth = auth;
        this.recorder = recorder;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
        this.configRepository = configRepository;
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public Status status() {
        IntakeRelayConfigEntity config = configs.get();
        Instant now = clock.instant();
        DicomDiscoveryEndpointEntity endpoint = config.getEndpointId() == null ? null : endpoints.findById(config.getEndpointId()).orElse(null);
        Instant since = now.minus(Duration.ofHours(24));
        long failed = arrivals.countByLookupState(IntakeRelayArrivalEntity.Lookup.FAILED);
        long pending = arrivals.countByLookupState(IntakeRelayArrivalEntity.Lookup.PENDING);
        Instant lastRun = recorder.lastRun(IntakeRelayJob.JOB_NAME).map(r -> r.getFinishedAt() == null ? r.getStartedAt() : r.getFinishedAt()).orElse(null);

        HealthStatus health;
        String message;

        if (!config.isEnabled()) {
            health = HealthStatus.UNKNOWN;
            message = "Switched off. Events are refused until it is switched on.";
        } else if (!auth.configured()) {
            health = HealthStatus.DOWN;
            message = "No credential is configured, so the relay agent cannot authenticate (prism.intake.relay.token-sha256).";
        } else if (endpoint == null) {
            health = HealthStatus.DOWN;
            message = "The archive endpoint used for the study lookup no longer exists. Choose one.";
        } else if (lastRun == null || Duration.between(lastRun, now).compareTo(Duration.ofMinutes(5)) > 0) {
            health = HealthStatus.DEGRADED;
            message = "Accepting events, but the job that settles them has not run in the last 5 minutes.";
        } else if (failed > 0) {
            health = HealthStatus.DEGRADED;
            message = failed + " study lookup(s) failed after every attempt. Those studies are still in Upcoming; retry the lookup when the archive is reachable.";
        } else {
            health = HealthStatus.HEALTHY;
            message = "Accepting events and settling them.";
        }

        return new Status(config.isEnabled(), config.getActivatedAt(), config.getEndpointId(), endpoint == null ? null : endpoint.getName(),
                endpoint != null && endpoint.isEnabled(), config.getSettleSeconds(), config.getMaxLookupAttempts(), auth.configured(), events.lastReceivedAt(),
                events.countByOutcomeAndReceivedAtAfter("ACCEPTED", since), events.countByOutcomeAndReceivedAtAfter("HISTORICAL", since),
                arrivals.countByState(IntakeRelayArrivalEntity.State.ARRIVING), arrivals.countByState(IntakeRelayArrivalEntity.State.SETTLED),
                pending, failed, lastRun, health, message);
    }

    /** The endpoints that can answer a one-study lookup (DICOMweb). */
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<DicomDiscoveryEndpointEntity> lookupEndpoints() {
        return endpoints.findAll().stream().filter(e -> e.getMethod() != DiscoveryMethod.CFIND_ONLY).filter(e -> e.getQidoBaseUrl() != null && !e.getQidoBaseUrl().isBlank())
                .sorted(java.util.Comparator.comparing(DicomDiscoveryEndpointEntity::getName, String.CASE_INSENSITIVE_ORDER)).toList();
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<IntakeRelayArrivalEntity> recent() {
        return arrivals.findTop100ByOrderByLastEventAtDesc();
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<IntakeRelayArrivalEntity> failedLookups() {
        return arrivals.findTop100ByLookupStateOrderByLastEventAtDesc(IntakeRelayArrivalEntity.Lookup.FAILED);
    }

    // ------------------------------------------------------------------ changing

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public IntakeRelayConfigEntity update(Settings settings) {
        IntakeRelayConfigEntity config = configs.get();
        Instant now = clock.instant();

        if (settings.settleSeconds() < 10 || settings.settleSeconds() > 3600) {
            throw new InvalidSettingsException("The settling window must be between 10 seconds and 1 hour.");
        }

        if (settings.maxLookupAttempts() < 1 || settings.maxLookupAttempts() > 50) {
            throw new InvalidSettingsException("The number of lookup attempts must be between 1 and 50.");
        }

        DicomDiscoveryEndpointEntity endpoint = settings.endpointId() == null ? null : endpoints.findById(settings.endpointId()).orElse(null);

        if (settings.endpointId() != null && endpoint == null) {
            throw new InvalidSettingsException("That archive endpoint no longer exists.");
        }

        if (endpoint != null && (endpoint.getMethod() == DiscoveryMethod.CFIND_ONLY || endpoint.getQidoBaseUrl() == null || endpoint.getQidoBaseUrl().isBlank())) {
            throw new InvalidSettingsException("The lookup needs an endpoint with a DICOMweb (QIDO-RS) address.");
        }

        if (settings.enabled()) {
            if (endpoint == null) {
                throw new InvalidSettingsException("Choose the archive endpoint the study lookup uses before switching the relay on.");
            }

            if (!auth.configured()) {
                throw new InvalidSettingsException("No relay credential is configured on the server (prism.intake.relay.token-sha256), so no agent could authenticate. "
                        + "Configure one first.");
            }
        }

        boolean wasEnabled = config.isEnabled();

        config.setEnabled(settings.enabled());
        config.setEndpointId(settings.endpointId());
        config.setSettleSeconds(settings.settleSeconds());
        config.setMaxLookupAttempts(settings.maxLookupAttempts());
        config.setUpdatedAt(now);
        config.setUpdatedBy(currentUser.getUsername());

        if (settings.enabled() && config.getActivatedAt() == null) {
            config.setActivatedAt(now); // from now on: what arrived before is history
        }

        IntakeRelayConfigEntity saved = configRepository.saveAndFlush(config);

        audit.logEvent(null, settings.enabled() == wasEnabled ? "INTAKE_RELAY_CHANGED" : settings.enabled() ? "INTAKE_RELAY_ENABLED" : "INTAKE_RELAY_DISABLED",
                "The BMS_CACHE study-arrival relay was " + (settings.enabled() == wasEnabled ? "reconfigured" : settings.enabled() ? "switched on" : "switched off")
                        + " (settling window " + settings.settleSeconds() + " s)", null, null, currentUser.getUsername(), false);

        return saved;
    }

    /** Puts a study whose lookup gave up (or is waiting) back in the queue to be looked up now. */
    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public void retryLookup(Long arrivalId) {
        IntakeRelayArrivalEntity arrival = arrivals.findById(arrivalId).orElseThrow(() -> new InvalidSettingsException("That arrival no longer exists."));

        if (arrival.getLookupState() == IntakeRelayArrivalEntity.Lookup.DONE) {
            return;
        }

        arrival.setLookupState(IntakeRelayArrivalEntity.Lookup.PENDING);
        arrival.setLookupAttempts(0);
        arrival.setNextAttemptAt(clock.instant());
        arrival.setUpdatedAt(clock.instant());

        // an arrival that never settled stays in the settle queue (its next attempt is now); a settled one is picked up by the lookup retry
        arrivals.save(arrival);

        audit.logEvent(null, "INTAKE_RELAY_LOOKUP_RETRIED", "A study lookup of the BMS_CACHE relay was queued to run again", null, null, currentUser.getUsername(), false);
    }
}
