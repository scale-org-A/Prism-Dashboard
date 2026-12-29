package com.bms.processing.service.health;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.JobRunRecorder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Duration;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * Keeps the list of monitored components in step with what exists: the built-in ones, one per configured archive and DICOM
 * peer, one per scheduled job. New components that contact another system are created DISABLED; only a system
 * administrator turns them on. What an administrator set (enabled, criticality, interval, grouping) is never overwritten;
 * only names that follow their source are refreshed. A component whose source is gone is removed with its history.
 */
@Component
public class HealthComponentRegistry {

    private final HealthComponentRepository components;
    private final HealthCheckResultRepository results;
    private final DicomDiscoveryEndpointRepository endpoints;
    private final DicomConfigRepository dicomConfigs;
    private final JobRunRecorder recorder;
    private final TransactionTemplate transaction;
    private final Clock clock;

    public HealthComponentRegistry(
            HealthComponentRepository components,
            HealthCheckResultRepository results,
            DicomDiscoveryEndpointRepository endpoints,
            DicomConfigRepository dicomConfigs,
            JobRunRecorder recorder,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.components = components;
        this.results = results;
        this.endpoints = endpoints;
        this.dicomConfigs = dicomConfigs;
        this.recorder = recorder;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    public void sync() {
        transaction.executeWithoutResult(status -> {
            Set<String> wanted = new HashSet<>();

            wanted.add(ensure("database", HealthKind.DATABASE, "PostgreSQL database", "Core platform", null, HealthCriticality.CRITICAL, 60));
            wanted.add(ensure("application", HealthKind.APPLICATION, "Application", "Core platform", null, HealthCriticality.CRITICAL, 60));
            wanted.add(ensure("storage", HealthKind.FILE_STORAGE, "File storage", "Core platform", null, HealthCriticality.CRITICAL, 300));
            wanted.add(ensure("outbox", HealthKind.EMAIL_OUTBOX, "Email queue", "Email", null, HealthCriticality.IMPORTANT, 120));
            wanted.add(ensure("keycloak", HealthKind.KEYCLOAK, "Keycloak", "Identity", null, HealthCriticality.CRITICAL, 300));
            wanted.add(ensure("smtp", HealthKind.SMTP, "Mail server", "Email", null, HealthCriticality.IMPORTANT, 900));

            for (DicomDiscoveryEndpointEntity endpoint : endpoints.findAllByOrderByNameAsc()) {
                wanted.add(ensure("endpoint:" + endpoint.getId(), HealthKind.DISCOVERY_ENDPOINT, "Archive: " + endpoint.getName(),
                        "Imaging archives", endpoint.getSiteName(), HealthCriticality.IMPORTANT, 300));
            }

            for (DicomConfigEntity config : dicomConfigs.findAll()) {
                wanted.add(ensure("echo:" + config.getId(), HealthKind.DICOM_ECHO, "DICOM: " + config.getConfigName(),
                        "Imaging archives", null, HealthCriticality.IMPORTANT, 300));
            }

            for (Map.Entry<String, Duration> job : recorder.expectations().entrySet()) {
                wanted.add(ensure("job:" + job.getKey(), HealthKind.SCHEDULED_JOB, "Job: " + job.getKey(), "Scheduled jobs", null,
                        HealthCriticality.IMPORTANT, (int) Math.max(60, Math.min(86_400, job.getValue().toSeconds()))));
            }

            // sources that no longer exist: remove the component and its history
            for (HealthComponentEntity existing : components.findAll()) {
                if (!wanted.contains(existing.getComponentKey())) {
                    results.deleteByComponentId(existing.getId());
                    components.delete(existing);
                }
            }
        });
    }

    private String ensure(String key, HealthKind kind, String name, String system, String site, HealthCriticality criticality, int intervalSeconds) {
        HealthComponentEntity c = components.findByComponentKey(key).orElse(null);

        if (c == null) {
            c = new HealthComponentEntity();
            c.setComponentKey(key);
            c.setKind(kind);
            c.setSystemName(system);
            c.setSiteName(site == null || site.isBlank() ? null : site.trim());
            c.setCriticality(criticality);
            c.setIntervalSeconds(intervalSeconds);
            c.setEnabled(!kind.isExternal());
            c.setCreatedAt(clock.instant());
        }

        c.setDisplayName(name.length() > 120 ? name.substring(0, 120) : name);
        components.save(c);

        return key;
    }
}
