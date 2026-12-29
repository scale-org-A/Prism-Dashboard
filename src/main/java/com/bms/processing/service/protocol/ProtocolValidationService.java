package com.bms.processing.service.protocol;

import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.entity.ProtocolValidationEntity;
import com.bms.processing.entity.StudySeriesEntity;
import com.bms.processing.model.CaseIssueSource;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.CaseIssueType;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.model.ValidationResult;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.ProtocolRequirementRepository;
import com.bms.processing.repository.ProtocolRuleRepository;
import com.bms.processing.repository.ProtocolValidationRepository;
import com.bms.processing.repository.StudySeriesRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.discovery.CFindDiscoveryClient;
import com.bms.processing.service.discovery.DiscoveryException;
import com.bms.processing.service.discovery.QidoRsDiscoveryClient;
import com.bms.processing.service.discovery.SeriesData;
import com.bms.processing.service.discovery.SeriesMetadataClient;
import com.bms.processing.service.protocol.ProtocolEvaluator.Evaluation;
import com.bms.processing.service.protocol.ProtocolEvaluator.RequirementFinding;
import com.bms.processing.service.protocol.ProtocolEvaluator.Status;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.locks.ReentrantLock;
import java.util.stream.Collectors;

/**
 * Compares the series of a settled study with the protocol rule that applies to it, stores the result, and keeps the
 * case's issues in step with it.
 *
 * <ul>
 *   <li><b>Only settled studies.</b> A study that is still changing, or whose completeness cannot be judged, is not
 *       validated: a missing series may simply not have arrived. Staff can attest completeness first.</li>
 *   <li><b>Read-only towards the archive.</b> Only series queries are sent (QIDO-RS, then C-FIND unless the failure was an
 *       authentication error).</li>
 *   <li><b>Results state their basis.</b> PASS means the required series were detected by the rule's patterns; the
 *       evidence level says whether that rests on names or on acquisition attributes. Unknown stays unknown.</li>
 *   <li><b>Issues.</b> A failing study confirmed for a case raises ONE blocking case issue, linked by id to that
 *       validation. Only an issue created here is ever resolved here, when the study passes, is accepted by staff, or the
 *       link is removed; an issue a person created is never touched.</li>
 *   <li><b>Overrides.</b> Staff may accept a study that did not pass, with a reason that is audited. The override belongs
 *       to the exact series set it was given for: if the archive reports different series later, it no longer applies.</li>
 * </ul>
 *
 * The engine ({@link #validateStudy}) has no permission check of its own and is meant for the background job, which runs it
 * through {@code SystemSecurity} because raising or resolving a case issue goes through the secured issue service; the
 * methods people reach are secured and call it.
 */
@Service
public class ProtocolValidationService {

    private static final Logger log = LoggerFactory.getLogger(ProtocolValidationService.class);

    /** The name recorded as the creator of an issue raised by validation. */
    public static final String ACTOR = "protocol-validation";

    /** A fixed set of locks shared by all studies (by id), so memory stays bounded however many studies there are. */
    private static final ReentrantLock[] LOCKS = java.util.stream.Stream.generate(ReentrantLock::new).limit(64).toArray(ReentrantLock[]::new);

    public enum OutcomeStatus {
        VALIDATED, UNCHANGED, NO_RULE, NOT_SETTLED, ARCHIVE_ERROR, NOT_FOUND
    }

    public record Outcome(OutcomeStatus status, String message, ProtocolValidationEntity validation) {
    }

    /** What is stored in the {@code detail} column, and shown back to staff. */
    public record StoredDetail(List<RequirementFinding> requirements, List<String> unexpectedSeries, List<String> notes) {
    }

    public record View(ProtocolValidationEntity validation, StoredDetail detail) {

        /** FAIL, WARNING or UNKNOWN that a person accepted does not count as a problem any more. */
        public boolean accepted() {
            return validation.isOverridden();
        }
    }

    private final DiscoveredStudyRepository studies;
    private final DicomDiscoveryEndpointRepository endpoints;
    private final CaseRecordRepository cases;
    private final CaseIssueRepository issues;
    private final ProtocolRuleRepository rules;
    private final ProtocolRequirementRepository requirements;
    private final StudySeriesRepository seriesRepository;
    private final ProtocolValidationRepository validations;
    private final QidoRsDiscoveryClient qido;
    private final CFindDiscoveryClient cfind;
    private final CaseIssueService issueService;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final ApplicationEventPublisher events;
    private final TransactionTemplate transaction;
    private final Clock clock;
    private final ObjectMapper mapper = new ObjectMapper();

    public ProtocolValidationService(
            DiscoveredStudyRepository studies,
            DicomDiscoveryEndpointRepository endpoints,
            CaseRecordRepository cases,
            CaseIssueRepository issues,
            ProtocolRuleRepository rules,
            ProtocolRequirementRepository requirements,
            StudySeriesRepository seriesRepository,
            ProtocolValidationRepository validations,
            QidoRsDiscoveryClient qido,
            CFindDiscoveryClient cfind,
            CaseIssueService issueService,
            AuditEventService audit,
            CurrentUserService currentUser,
            ApplicationEventPublisher events,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.studies = studies;
        this.endpoints = endpoints;
        this.cases = cases;
        this.issues = issues;
        this.rules = rules;
        this.requirements = requirements;
        this.seriesRepository = seriesRepository;
        this.validations = validations;
        this.qido = qido;
        this.cfind = cfind;
        this.issueService = issueService;
        this.audit = audit;
        this.currentUser = currentUser;
        this.events = events;
        this.transaction = new TransactionTemplate(transactionManager);
        this.clock = clock;
    }

    // ------------------------------------------------------------------ what people see

    @PreAuthorize("@access.canRead(authentication)")
    public List<View> resultsForStudy(Long studyId) {
        return validations.findByStudyId(studyId).stream().map(v -> new View(v, detailOf(v))).toList();
    }

    /** The worst current outcome per study, for a list of studies (one query, not one per row). A study without a result is absent. */
    public record Summary(ValidationResult result, boolean accepted) {
    }

    @PreAuthorize("@access.canRead(authentication)")
    public java.util.Map<Long, Summary> summaryFor(java.util.Collection<Long> studyIds) {
        java.util.Map<Long, Summary> summaries = new java.util.HashMap<>();

        if (studyIds == null || studyIds.isEmpty()) {
            return summaries;
        }

        for (ProtocolValidationEntity v : validations.findByStudyIdIn(studyIds)) {
            summaries.merge(v.getStudyId(), new Summary(v.getResult(), v.isOverridden()),
                    (a, b) -> {
                        ValidationResult worst = ValidationResult.worst(a.result(), b.result());

                        return new Summary(worst, (a.result() == worst ? a.accepted() : b.accepted()));
                    });
        }

        return summaries;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<StudySeriesEntity> seriesForStudy(Long studyId) {
        return seriesRepository.findByStudyIdOrderBySeriesNumberAscIdAsc(studyId);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<View> failures() {
        return validations.findByResultOrderByEvaluatedAtDesc(ValidationResult.FAIL).stream()
                .filter(v -> !v.isOverridden()).map(v -> new View(v, detailOf(v))).toList();
    }

    // ------------------------------------------------------------------ what people do

    /** Fetches the study's series again and judges it. Needs edit rights. */
    @PreAuthorize("@access.canEdit(authentication)")
    public Outcome validateNow(Long studyId) {
        Outcome outcome = validateStudy(studyId, currentUser.getUsername(), true, false);

        if (outcome.status() == OutcomeStatus.VALIDATED) {
            ProtocolValidationEntity v = outcome.validation();
            audit.logEvent(v.getCaseRecordId(), "PROTOCOL_VALIDATED",
                    "Protocol check against rule '" + v.getRuleName() + "' (v" + v.getRuleVersion() + "): " + v.getResult().label(),
                    null, v.getResult().name(), currentUser.getUsername(), v.getCaseRecordId() != null);
        }

        return outcome;
    }

    /**
     * Records that a person accepts a study that did not pass. The reason is mandatory and audited; the stored result is
     * not changed. Passing studies cannot be overridden.
     */
    @PreAuthorize("@access.canEdit(authentication)")
    public ProtocolValidationEntity override(Long validationId, String reason) {
        String trimmed = reason == null ? "" : reason.trim();

        if (trimmed.length() < 10) {
            throw new IllegalArgumentException("Explain why the study is accepted (at least 10 characters).");
        }

        if (trimmed.length() > 1000) {
            throw new IllegalArgumentException("The reason is too long (1000 characters at most).");
        }

        return transaction.execute(status -> {
            ProtocolValidationEntity v = validations.findById(validationId)
                    .orElseThrow(() -> new IllegalArgumentException("Validation result not found."));

            if (v.getResult() == ValidationResult.PASS) {
                throw new IllegalArgumentException("A result that passed needs no override.");
            }

            v.setOverrideBy(currentUser.getUsername());
            v.setOverrideAt(clock.instant());
            v.setOverrideReason(trimmed);
            v.setOverrideFingerprint(v.getSeriesFingerprint());

            applyIssuePolicy(v, currentUser.getUsername());
            validations.save(v);

            audit.logEvent(v.getCaseRecordId(), "PROTOCOL_OVERRIDE",
                    "Study accepted despite protocol result " + v.getResult().label() + " (rule '" + v.getRuleName() + "'): " + trimmed,
                    v.getResult().name(), "ACCEPTED", currentUser.getUsername(), v.getCaseRecordId() != null);

            return v;
        });
    }

    @PreAuthorize("@access.canEdit(authentication)")
    public ProtocolValidationEntity clearOverride(Long validationId) {
        return transaction.execute(status -> {
            ProtocolValidationEntity v = validations.findById(validationId)
                    .orElseThrow(() -> new IllegalArgumentException("Validation result not found."));

            if (!v.isOverridden()) {
                return v;
            }

            v.setOverrideBy(null);
            v.setOverrideAt(null);
            v.setOverrideReason(null);
            v.setOverrideFingerprint(null);

            applyIssuePolicy(v, currentUser.getUsername());
            validations.save(v);

            audit.logEvent(v.getCaseRecordId(), "PROTOCOL_OVERRIDE_CLEARED",
                    "Acceptance of protocol result removed (rule '" + v.getRuleName() + "')", "ACCEPTED", v.getResult().name(),
                    currentUser.getUsername(), v.getCaseRecordId() != null);

            return v;
        });
    }

    // ------------------------------------------------------------------ the engine

    /**
     * Judges one study. Internal: no user context, called by the background job and by the secured methods above.
     *
     * @param refreshSeries fetch the series from the archive even when a copy is stored and the study has not changed
     * @param onlyIfNeeded  do nothing when the stored result is current (used by the job, which looks at many studies)
     */
    public Outcome validateStudy(Long studyId, String actor, boolean refreshSeries, boolean onlyIfNeeded) {
        // One run per study at a time: the job and a person acting on the same study would otherwise replace its stored
        // series and result at the same moment. (Several application instances are still covered by the unique keys.)
        ReentrantLock lock = LOCKS[(int) (studyId == null ? 0 : Math.floorMod(studyId, (long) LOCKS.length))];
        lock.lock();

        try {
            return validateLocked(studyId, actor, refreshSeries, onlyIfNeeded);
        } finally {
            lock.unlock();
        }
    }

    private Outcome validateLocked(Long studyId, String actor, boolean refreshSeries, boolean onlyIfNeeded) {
        DiscoveredStudyEntity study = studies.findById(studyId).orElse(null);

        if (study == null) {
            return new Outcome(OutcomeStatus.NOT_FOUND, "The study no longer exists.", null);
        }

        if (study.getCompleteness() == null || !study.getCompleteness().isSettled()) {
            return new Outcome(OutcomeStatus.NOT_SETTLED,
                    "The study has not settled yet. Wait for it to settle, or attest that it is complete first.", null);
        }

        DicomDiscoveryEndpointEntity endpoint = endpoints.findById(study.getEndpointId()).orElse(null);

        if (endpoint == null) {
            return new Outcome(OutcomeStatus.ARCHIVE_ERROR, "The archive this study came from no longer exists.", null);
        }

        CaseRecordEntity linkedCase = linkedCase(study);
        String site = linkedCase != null ? linkedCase.getSiteName() : endpoint.getSiteName();

        ProtocolRuleEntity rule = ProtocolRuleSelector
                .select(rules.findByEnabledTrueOrderByIdAsc(), site, study.getModalities(), study.getStudyDescription()).orElse(null);

        if (rule == null) {
            return new Outcome(OutcomeStatus.NO_RULE, "No protocol rule applies to this study.", null);
        }

        Optional<ProtocolValidationEntity> existing = validations.findByStudyIdAndRuleId(studyId, rule.getId());
        Long caseId = linkedCase == null ? null : linkedCase.getId();

        if (onlyIfNeeded && existing.isPresent() && !refreshSeries && isCurrent(existing.get(), study, rule, caseId)) {
            return new Outcome(OutcomeStatus.UNCHANGED, "The stored result is current.", existing.get());
        }

        List<SeriesData> series;

        try {
            series = seriesFor(study, endpoint, refreshSeries);
        } catch (DiscoveryException ex) {
            log.warn("Series of a study could not be fetched ({})", ex.kind());

            return new Outcome(OutcomeStatus.ARCHIVE_ERROR, "The archive could not be asked for the series: " + ex.getMessage(), null);
        }

        List<ProtocolRequirementEntity> lines = requirements.findByRuleIdOrderByPositionAscIdAsc(rule.getId());
        Evaluation evaluation = ProtocolEvaluator.evaluate(rule, lines, series);
        String fingerprint = ProtocolEvaluator.fingerprint(series);

        ProtocolValidationEntity saved;

        try {
            saved = transaction.execute(status -> store(study, rule, caseId, site, evaluation, series, fingerprint, actor));
        } catch (DataIntegrityViolationException ex) {
            // another run (the job and a person at the same moment) stored the first result for this study and rule:
            // judge once more on top of it instead of failing
            saved = transaction.execute(status -> store(study, rule, caseId, site, evaluation, series, fingerprint, actor));
        }

        return new Outcome(OutcomeStatus.VALIDATED, "Validated against rule '" + rule.getName() + "'.", saved);
    }

    private boolean isCurrent(ProtocolValidationEntity v, DiscoveredStudyEntity study, ProtocolRuleEntity rule, Long caseId) {
        boolean studyChanged = study.getLastChangedAt() != null && study.getLastChangedAt().isAfter(v.getEvaluatedAt());
        boolean ruleChanged = rule.getUpdatedAt() != null && rule.getUpdatedAt().isAfter(v.getEvaluatedAt());
        boolean linkChanged = !java.util.Objects.equals(v.getCaseRecordId(), caseId);

        return !studyChanged && !ruleChanged && !linkChanged;
    }

    private CaseRecordEntity linkedCase(DiscoveredStudyEntity study) {
        // a suggested match is only a suggestion: the study belongs to a case once staff confirmed it
        if (study.getReviewStatus() != StudyReviewStatus.CONFIRMED || study.getMatchCaseId() == null) {
            return null;
        }

        return cases.findById(study.getMatchCaseId()).orElse(null);
    }

    /** The stored series when they are still good, otherwise a fresh copy from the archive (kept for next time). */
    private List<SeriesData> seriesFor(DiscoveredStudyEntity study, DicomDiscoveryEndpointEntity endpoint, boolean refresh) throws DiscoveryException {
        List<StudySeriesEntity> stored = seriesRepository.findByStudyIdOrderBySeriesNumberAscIdAsc(study.getId());
        boolean stale = stored.isEmpty() || refresh
                || (study.getLastChangedAt() != null && stored.stream().anyMatch(s -> s.getFetchedAt().isBefore(study.getLastChangedAt())));

        if (!stale) {
            return stored.stream().map(ProtocolValidationService::toData).toList();
        }

        List<SeriesData> fetched = fetch(endpoint, study.getStudyInstanceUid());
        Instant now = clock.instant();

        try {
            replaceSeries(study.getId(), fetched, now);
        } catch (DataIntegrityViolationException ex) {
            // two runs replaced the same study's series at once: the second simply replaces the first's copy
            replaceSeries(study.getId(), fetched, now);
        }

        return fetched;
    }

    private void replaceSeries(Long studyId, List<SeriesData> fetched, Instant now) {
        transaction.executeWithoutResult(status -> {
            seriesRepository.deleteByStudyId(studyId);
            seriesRepository.flush();
            seriesRepository.saveAll(fetched.stream().map(d -> toEntity(studyId, d, now)).toList());
        });
    }

    private List<SeriesData> fetch(DicomDiscoveryEndpointEntity endpoint, String studyInstanceUid) throws DiscoveryException {
        List<SeriesMetadataClient> methods = new ArrayList<>();
        DiscoveryMethod method = endpoint.getMethod();

        if (method == DiscoveryMethod.QIDO_ONLY || method == DiscoveryMethod.QIDO_THEN_CFIND) {
            methods.add(qido);
        }

        if (method == DiscoveryMethod.CFIND_ONLY || method == DiscoveryMethod.QIDO_THEN_CFIND) {
            methods.add(cfind);
        }

        DiscoveryException last = new DiscoveryException(DiscoveryException.Kind.CONFIGURATION, "No query method is configured for this archive.");

        for (SeriesMetadataClient client : methods) {
            try {
                return client.listSeries(endpoint, studyInstanceUid);
            } catch (DiscoveryException ex) {
                last = ex;

                if (!ex.allowsFallback()) {
                    break; // a second method will not fix wrong credentials
                }
            }
        }

        throw last;
    }

    private ProtocolValidationEntity store(
            DiscoveredStudyEntity study,
            ProtocolRuleEntity rule,
            Long caseId,
            String site,
            Evaluation evaluation,
            List<SeriesData> series,
            String fingerprint,
            String actor
    ) {
        ProtocolValidationEntity v = validations.findByStudyIdAndRuleId(study.getId(), rule.getId()).orElseGet(ProtocolValidationEntity::new);
        ValidationResult previous = v.getId() == null ? null : v.getResult();
        boolean overrideVoided = v.isOverridden() && !fingerprint.equals(v.getOverrideFingerprint());

        v.setStudyId(study.getId());
        v.setRuleId(rule.getId());
        v.setRuleName(rule.getName());
        v.setRuleVersion(rule.getVersion());
        v.setCaseRecordId(caseId);
        v.setResult(evaluation.result());
        v.setEvidence(evaluation.evidence());
        v.setDetail(write(new StoredDetail(evaluation.requirements(), evaluation.unexpectedSeries(), evaluation.notes())));
        v.setSeriesCount(series.size());
        v.setSeriesFingerprint(fingerprint);
        v.setEvaluatedAt(clock.instant());
        v.setEvaluatedBy(actor);

        if (overrideVoided) {
            v.setOverrideBy(null);
            v.setOverrideAt(null);
            v.setOverrideReason(null);
            v.setOverrideFingerprint(null);
            audit.logEvent(caseId, "PROTOCOL_OVERRIDE_CLEARED",
                    "Acceptance of protocol result removed because the archive now reports different series (rule '" + rule.getName() + "')",
                    "ACCEPTED", evaluation.result().name(), actor, caseId != null);
        }

        v = validations.save(v);
        applyIssuePolicy(v, actor);
        v = validations.save(v);

        boolean newlyFailing = evaluation.result() == ValidationResult.FAIL && !v.isOverridden()
                && (previous != ValidationResult.FAIL || overrideVoided);

        if (newlyFailing) {
            events.publishEvent(new ProtocolValidationFailed(v.getId(), study.getId(), caseId, site, fingerprint));
        }

        return v;
    }

    /**
     * Keeps the case's issues in step with a result. A failing, unaccepted result for a case raises one blocking issue
     * (recorded on the validation); any other state resolves that issue, and only that one.
     */
    private void applyIssuePolicy(ProtocolValidationEntity v, String actor) {
        boolean failing = v.getResult() == ValidationResult.FAIL && !v.isOverridden();
        CaseIssueEntity current = v.getCaseIssueId() == null ? null : issues.findById(v.getCaseIssueId()).orElse(null);
        boolean open = current != null && current.getStatus() == CaseIssueStatus.ACTIVE;

        if (failing && v.getCaseRecordId() != null) {
            if (!open) {
                CaseRecordEntity record = cases.findById(v.getCaseRecordId()).orElse(null);

                if (record != null) {
                    CaseIssueEntity created = issueService.createIssue(record, CaseIssueSource.ACQUISITION, CaseIssueType.INADEQUATE_SCAN_DATA, true,
                            "Protocol check: required series not found",
                            describe(v), ACTOR);
                    v.setCaseIssueId(created.getId());
                }
            }

            return;
        }

        if (open) {
            String note = v.isOverridden()
                    ? "The study was accepted by " + v.getOverrideBy() + "."
                    : v.getResult() == ValidationResult.FAIL ? "The study is no longer linked to this case."
                    : "The study now passes its protocol check (" + v.getResult().label() + ").";

            issueService.resolveIssue(current, actor == null ? ACTOR : actor, note);
        }

        v.setCaseIssueId(null);
    }

    private String describe(ProtocolValidationEntity v) {
        StoredDetail detail = detailOf(v);
        String missing = detail == null ? "" : detail.requirements().stream()
                .filter(f -> f.status() == Status.NOT_MET).map(RequirementFinding::name).collect(Collectors.joining(", "));

        return "Rule '" + v.getRuleName() + "' (version " + v.getRuleVersion() + "): " + (missing.isBlank() ? "required series not found" : "not met: " + missing)
                + ". Open Upcoming, then the study, to see the series and the evidence level.";
    }

    // ------------------------------------------------------------------ mapping

    private StoredDetail detailOf(ProtocolValidationEntity v) {
        if (v.getDetail() == null || v.getDetail().isBlank()) {
            return new StoredDetail(List.of(), List.of(), List.of());
        }

        try {
            return mapper.readValue(v.getDetail(), StoredDetail.class);
        } catch (JsonProcessingException ex) {
            return new StoredDetail(List.of(), List.of(), List.of("The stored detail could not be read."));
        }
    }

    private String write(StoredDetail detail) {
        try {
            return mapper.writeValueAsString(detail);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Could not store the validation detail", ex);
        }
    }

    private static SeriesData toData(StudySeriesEntity e) {
        return new SeriesData(e.getSeriesInstanceUid(), e.getSeriesNumber(), e.getModality(), e.getSeriesDescription(),
                e.getProtocolName(), e.getSequenceName(), e.getManufacturer(), e.getInstanceCount());
    }

    private static StudySeriesEntity toEntity(Long studyId, SeriesData d, Instant now) {
        StudySeriesEntity e = new StudySeriesEntity();
        e.setStudyId(studyId);
        e.setSeriesInstanceUid(d.seriesInstanceUid());
        e.setSeriesNumber(d.seriesNumber());
        e.setModality(d.modality());
        e.setSeriesDescription(cut(d.seriesDescription(), 255));
        e.setProtocolName(cut(d.protocolName(), 255));
        e.setSequenceName(cut(d.sequenceName(), 100));
        e.setManufacturer(cut(d.manufacturer(), 100));
        e.setInstanceCount(d.instanceCount());
        e.setFetchedAt(now);

        return e;
    }

    private static String cut(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
