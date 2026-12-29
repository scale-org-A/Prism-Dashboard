package com.bms.processing.service.protocol;

import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.ProtocolRuleRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.protocol.ProtocolValidationService.Outcome;
import com.bms.processing.service.protocol.ProtocolValidationService.OutcomeStatus;
import jakarta.annotation.PostConstruct;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.domain.PageRequest;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * Judges settled studies that have no current protocol result: new ones, ones the archive changed, ones whose rule changed
 * and ones a person just linked to a case. Does nothing while no rule is enabled, so a system without rules never asks an
 * archive anything.
 *
 * Bounded on purpose: at most {@code MAX_ARCHIVE_CALLS} studies per run are sent to an archive, and a study the archive
 * could not answer for is left alone for a growing time (to one hour). Only the newest {@code PAGES * PAGE} settled studies
 * are considered; for an older study staff use "Validate now".
 */
@Component
public class ProtocolValidationJob {

    public static final String JOB_NAME = "protocol-validation";
    static final int PAGE = 200;
    static final int PAGES = 5;
    static final int MAX_ARCHIVE_CALLS = 20;
    static final Duration MAX_BACKOFF = Duration.ofHours(1);

    private final DiscoveredStudyRepository studies;
    private final ProtocolRuleRepository rules;
    private final ProtocolValidationService validation;
    private final JobRunRecorder recorder;
    private final Clock clock;
    private final long intervalSeconds;
    private final Map<Long, Instant> notBefore = new ConcurrentHashMap<>();
    private final Map<Long, Integer> failures = new ConcurrentHashMap<>();

    public ProtocolValidationJob(
            DiscoveredStudyRepository studies,
            ProtocolRuleRepository rules,
            ProtocolValidationService validation,
            JobRunRecorder recorder,
            Clock clock,
            @Value("${prism.protocol-validation.interval-seconds:300}") long intervalSeconds
    ) {
        this.studies = studies;
        this.rules = rules;
        this.validation = validation;
        this.recorder = recorder;
        this.clock = clock;
        this.intervalSeconds = Math.max(60, intervalSeconds);
    }

    @PostConstruct
    void register() {
        recorder.expect(JOB_NAME, Duration.ofSeconds(intervalSeconds));
    }

    @Scheduled(fixedDelayString = "${prism.protocol-validation.interval-seconds:300}", initialDelayString = "150", timeUnit = TimeUnit.SECONDS)
    public void run() {
        recorder.run(JOB_NAME, () -> {
            Counts c = runOnce();

            if (c.archiveErrors() > 0) {
                throw new JobRunRecorder.JobFailure(c.validated() + " validated, " + c.archiveErrors() + " could not be fetched from the archive");
            }

            return c.validated() + " validated";
        });
    }

    public record Counts(int examined, int validated, int archiveErrors) {
    }

    public Counts runOnce() {
        if (rules.findByEnabledTrueOrderByIdAsc().isEmpty()) {
            return new Counts(0, 0, 0);
        }

        Instant now = clock.instant();
        int examined = 0;
        int validated = 0;
        int archiveErrors = 0;
        int archiveCalls = 0;

        for (int page = 0; page < PAGES && archiveCalls < MAX_ARCHIVE_CALLS; page++) {
            List<DiscoveredStudyEntity> batch = studies.findByCompletenessInOrderByLastChangedAtDesc(
                    EnumSet.of(StudyCompleteness.STABLE, StudyCompleteness.ATTESTED), PageRequest.of(page, PAGE));

            if (batch.isEmpty()) {
                break;
            }

            for (DiscoveredStudyEntity study : batch) {
                if (archiveCalls >= MAX_ARCHIVE_CALLS) {
                    break;
                }

                Instant waitUntil = notBefore.get(study.getId());

                if (waitUntil != null && waitUntil.isAfter(now)) {
                    continue;
                }

                examined++;
                Outcome outcome = SystemSecurity.run(() -> validation.validateStudy(study.getId(), ProtocolValidationService.ACTOR, false, true));

                if (outcome.status() == OutcomeStatus.VALIDATED) {
                    validated++;
                    archiveCalls++;
                    failures.remove(study.getId());
                    notBefore.remove(study.getId());
                } else if (outcome.status() == OutcomeStatus.ARCHIVE_ERROR) {
                    archiveErrors++;
                    archiveCalls++;
                    int n = failures.merge(study.getId(), 1, Integer::sum);
                    notBefore.put(study.getId(), now.plus(backoff(n)));
                }
            }

            if (batch.size() < PAGE) {
                break;
            }
        }

        return new Counts(examined, validated, archiveErrors);
    }

    static Duration backoff(int failures) {
        long minutes = Math.min(MAX_BACKOFF.toMinutes(), 5L * (1L << Math.min(Math.max(failures, 1) - 1, 10)));

        return Duration.ofMinutes(minutes);
    }
}
