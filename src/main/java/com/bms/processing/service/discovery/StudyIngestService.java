package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.StudyMatchingRuleRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.discovery.IncomingStudyEvent.Kind;
import com.bms.processing.service.discovery.StudyMatcher.CaseCandidate;
import com.bms.processing.service.discovery.StudyMatcher.MatchResult;
import com.bms.processing.service.discovery.StudyMatcher.StudyFacts;
import com.bms.processing.service.discovery.StudyStabilizer.Observation;
import com.bms.processing.service.discovery.StudyStabilizer.Settings;
import com.bms.processing.service.discovery.StudyStabilizer.State;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Turns what an archive reported into stored studies: de-duplicates by (endpoint, Study Instance UID), tracks
 * stabilization, and matches against existing cases. Internal engine: it has no user context and is called by the
 * poller; the secured entry points for people are {@code IncomingStudyService} and {@code DiscoveryEndpointService}.
 *
 * Matching only records a suggestion. The one thing it may do to cases is create an Upcoming case for a study no case accounts for
 * (see createCaseWhenNothingAccountsForTheStudy); it never moves a case to Acquired, and linking and any status change need a person.
 */
@Service
public class StudyIngestService {

    public record IngestSummary(int created, int updated, int needsReview, int unmatched, int matched, int incomplete) {

        public static IngestSummary empty() {
            return new IngestSummary(0, 0, 0, 0, 0, 0);
        }

        public IngestSummary plus(IngestSummary other) {
            return new IngestSummary(created + other.created, updated + other.updated, needsReview + other.needsReview,
                    unmatched + other.unmatched, matched + other.matched, incomplete + other.incomplete);
        }
    }

    private final DiscoveredStudyRepository studies;
    private final StudyMatchingRuleRepository ruleRepository;
    private final CaseRecordRepository cases;
    private final ApplicationEventPublisher events;
    private final AuditEventService audit;

    public StudyIngestService(
            DiscoveredStudyRepository studies,
            StudyMatchingRuleRepository ruleRepository,
            CaseRecordRepository cases,
            ApplicationEventPublisher events,
            AuditEventService audit
    ) {
        this.studies = studies;
        this.ruleRepository = ruleRepository;
        this.cases = cases;
        this.events = events;
        this.audit = audit;
    }

    /** Who the audit trail names for what the poller does by itself. */
    static final String SYSTEM = "SYSTEM";

    @Transactional
    public IngestSummary ingest(DicomDiscoveryEndpointEntity endpoint, List<DiscoveredStudyData> data, Instant now) {
        return ingest(endpoint, data, now, true);
    }

    /**
     * 10202026 For studies an archive REPORTED (the study-arrival relay): every study becomes an intake candidate for review, but none
     * becomes a patient case by itself, whatever the endpoint is set to. A person decides which studies belong to the Prism workflow.
     */
    @Transactional
    public IngestSummary ingestForReview(DicomDiscoveryEndpointEntity endpoint, List<DiscoveredStudyData> data, Instant now) {
        return ingest(endpoint, data, now, false);
    }

    private IngestSummary ingest(DicomDiscoveryEndpointEntity endpoint, List<DiscoveredStudyData> data, Instant now, boolean mayCreateCases) {
        IngestSummary summary = IngestSummary.empty();
        MatchingRules rules = rulesFor(endpoint);
        Settings settings = settingsFor(endpoint);

        for (DiscoveredStudyData item : data) {
            if (item.studyInstanceUid() == null || item.studyInstanceUid().isBlank()) {
                continue;
            }

            summary = summary.plus(upsert(endpoint, item, now, rules, settings, mayCreateCases));
        }

        return summary;
    }

    /** Re-runs matching for one open study, for example after staff created the missing case. */
    @Transactional
    public DiscoveredStudyEntity rematch(DiscoveredStudyEntity study, DicomDiscoveryEndpointEntity endpoint) {
        if (!study.getReviewStatus().isClosed()) {
            applyMatch(study, endpoint, rulesFor(endpoint));
        }

        return studies.save(study);
    }

    /** Studies this cycle did not see again can still become stable as time passes. */
    @Transactional
    public int reevaluateUnseen(DicomDiscoveryEndpointEntity endpoint, Instant cycleStart, Instant now) {
        Settings settings = settingsFor(endpoint);
        int changed = 0;

        for (DiscoveredStudyEntity study : studies.findByEndpointIdAndCompletenessAndLastSeenAtBefore(
                endpoint.getId(), StudyCompleteness.STABILIZING, cycleStart)) {
            State before = stateOf(study);
            State after = StudyStabilizer.reevaluate(before, now, settings, study.getExpectedInstanceCount());

            if (after.completeness() != before.completeness()) {
                applyState(study, after);
                studies.save(study);
                changed++;

                if (after.completeness() == StudyCompleteness.INCOMPLETE) {
                    publish(study, Kind.INCOMPLETE_TRANSFER);
                }
            }
        }

        return changed;
    }

    // ------------------------------------------------------------------ one study

    private IngestSummary upsert(
            DicomDiscoveryEndpointEntity endpoint,
            DiscoveredStudyData item,
            Instant now,
            MatchingRules rules,
            Settings settings,
            boolean mayCreateCases
    ) {
        DiscoveredStudyEntity study = studies
                .findByEndpointIdAndStudyInstanceUid(endpoint.getId(), item.studyInstanceUid())
                .orElse(null);

        boolean isNew = study == null;
        boolean identityChanged = false;
        boolean imagesChanged = false;

        if (isNew) {
            study = new DiscoveredStudyEntity();
            study.setEndpointId(endpoint.getId());
            study.setStudyInstanceUid(item.studyInstanceUid());
            study.setFirstSeenAt(now);
            study.setLastChangedAt(now);
            identityChanged = true;
        } else {
            identityChanged = identityDiffers(study, item);
        }

        copyDescriptive(study, item);
        study.setLastSeenAt(now);

        Observation observation = new Observation(item.seriesCount(), item.instanceCount());
        StudyCompleteness previousCompleteness = isNew ? null : study.getCompleteness();
        State next;

        if (isNew) {
            next = StudyStabilizer.firstSeen(observation, now, settings, study.getExpectedInstanceCount());
        } else {
            State previous = stateOf(study);
            boolean countsSame = Objects.equals(previous.instanceCount(), observation.instanceCount())
                    && (observation.seriesCount() == null || Objects.equals(previous.seriesCount(), observation.seriesCount()));

            imagesChanged = !countsSame;

            if (countsSame && previous.completeness() == StudyCompleteness.INCOMPLETE && study.getCompletenessSetBy() != null) {
                // A person marked this incomplete; unchanged counts must not silently overrule them.
                next = new State(previous.seriesCount(), previous.instanceCount(), previous.firstSeenAt(),
                        previous.lastChangedAt(), previous.stablePolls() + 1, previous.completeness(), previous.basis());
            } else {
                next = StudyStabilizer.observe(previous, observation, now, settings, study.getExpectedInstanceCount());

                if (next.completeness() != previous.completeness() || !countsSame) {
                    // the stabilizer decides again; a stale staff attribution no longer applies
                    study.setCompletenessSetBy(null);
                    study.setCompletenessSetAt(null);
                }
            }
        }

        applyState(study, next);

        // Images that arrived or changed after staff verified completeness: that verification no longer describes the study.
        if (imagesChanged && study.isCompletenessVerified()) {
            study.setCompletenessVerified(false);
            study.setVerifiedAt(null);
            study.setVerifiedBy(null);
            auditAutomatic(study.getMatchCaseId(), "STUDY_IMAGES_CHANGED",
                    "Study #" + study.getId() + " changed after its completeness was verified; completeness must be verified again");
        }

        StudyReviewStatus previousStatus = isNew ? null : study.getReviewStatus();
        Long previousMatchCase = isNew ? null : study.getMatchCaseId();
        boolean previousMismatch = !isNew && study.isDemographicMismatch();

        boolean caseCreated = false;

        if (!study.getReviewStatus().isClosed() && (isNew || identityChanged || needsPeriodicRematch(study))) {
            applyMatch(study, endpoint, rules);
            caseCreated = mayCreateCases && createCaseWhenNothingAccountsForTheStudy(study, endpoint);
        }

        study = studies.save(study);

        if (!caseCreated) { // an automatic creation has its own, fuller audit record
            auditAutomaticDecision(study, isNew, previousStatus, previousMatchCase);
        }


        publishChanges(study, isNew, previousStatus, previousMismatch, previousCompleteness);

        return new IngestSummary(
                isNew ? 1 : 0,
                isNew ? 0 : 1,
                study.getReviewStatus() == StudyReviewStatus.REVIEW_REQUIRED ? 1 : 0,
                study.getReviewStatus() == StudyReviewStatus.UNMATCHED ? 1 : 0,
                study.getReviewStatus() == StudyReviewStatus.MATCHED ? 1 : 0,
                study.getCompleteness() == StudyCompleteness.INCOMPLETE ? 1 : 0);
    }

    /**
     * A study no case accounts for becomes an Upcoming case, once. Every condition is a way of NOT creating one:
     * <ul>
     *   <li>the endpoint is not set to create cases;</li>
     *   <li>a case was already created for this study, or the case it belonged to was permanently deleted (so repeated polling,
     *       or a deleted patient, can never produce another case);</li>
     *   <li>the study lacks a surname or any identifier;</li>
     *   <li>any existing case shares an identifier with the study (patient ID, accession, or surname with birth date): then it
     *       may be that patient, and a person decides.</li>
     * </ul>
     * Nothing moves the new case to Acquired: staff still verify identity, association and completeness first.
     */
    private boolean createCaseWhenNothingAccountsForTheStudy(DiscoveredStudyEntity study, DicomDiscoveryEndpointEntity endpoint) {
        if (study.getReviewStatus() != StudyReviewStatus.UNMATCHED
                || !endpoint.isAutoCreateCases()
                || study.isCaseAutoCreateBlocked()
                || study.getCreatedCaseId() != null
                || !StudyCaseFactory.hasEnoughMetadata(study)
                || !candidatesFor(study).isEmpty()
                || sharesAnIdentifierWithAPatientPendingDeletion(study)) {
            return false;
        }

        CaseRecordEntity created = StudyCaseFactory.from(study, endpoint).map(record -> {
            // linked to the study it was made from, so later polls recognise it with full confidence; staff verification is separate
            record.setStudyInstanceUid(study.getStudyInstanceUid());
            record.setDicomLinked(true);

            return cases.save(record);
        }).orElse(null);

        if (created == null) {
            return false;
        }

        study.setCreatedCaseId(created.getId());
        study.setCaseCreatedBy(SYSTEM);
        study.setCaseAutoCreateBlocked(true);
        study.setMatchCaseId(created.getId());
        study.setMatchConfidence(100);
        study.setReviewStatus(StudyReviewStatus.MATCHED);
        study.setMatchEvidence("CASE_CREATED_FROM_STUDY: no existing case shared an identifier with this study, "
                + "so an Upcoming case was created from its metadata. It still needs staff verification.");

        auditAutomatic(created.getId(), "CASE_AUTO_CREATED",
                "Upcoming case created automatically from discovered study " + shortUid(study) + " (archive #" + study.getEndpointId()
                        + "); identity, study association and image completeness still need staff verification");

        return true;
    }

    /**
     * A patient marked for deletion is hidden from matching, but may still be restored. A study that shares an identifier with
     * one must not quietly start a second record for the same person, so staff decide.
     */
    private boolean sharesAnIdentifierWithAPatientPendingDeletion(DiscoveredStudyEntity study) {
        String pending = CaseRecordEntity.DELETION_PENDING;

        return !cases.findByStudyInstanceUidAndDeletionStatus(study.getStudyInstanceUid(), pending).isEmpty()
                || notBlank(study.getPatientId()) && !cases.findByPatientIdIgnoreCaseAndDeletionStatus(study.getPatientId().trim(), pending).isEmpty()
                || notBlank(study.getAccessionNumber())
                        && !cases.findByAccessionNumberIgnoreCaseAndDeletionStatus(study.getAccessionNumber().trim(), pending).isEmpty();
    }

    /** What the poller decided on its own, for the audit trail. Only a change is recorded, so repeated polls add nothing. */
    private void auditAutomaticDecision(
            DiscoveredStudyEntity study, boolean isNew, StudyReviewStatus previousStatus, Long previousMatchCase) {
        StudyReviewStatus status = study.getReviewStatus();
        boolean changed = isNew || previousStatus != status || !Objects.equals(previousMatchCase, study.getMatchCaseId());

        if (!changed) {
            return;
        }

        if (status == StudyReviewStatus.MATCHED) {
            auditAutomatic(study.getMatchCaseId(), "STUDY_MATCHED", "Discovered study #" + study.getId()
                    + " matched to this case as a candidate (confidence " + study.getMatchConfidence()
                    + "); staff must verify it before the images can be marked received");
        } else if (status == StudyReviewStatus.REVIEW_REQUIRED || status == StudyReviewStatus.UNMATCHED) {
            auditAutomatic(study.getMatchCaseId(), "STUDY_NEEDS_MATCHING", "Discovered study #" + study.getId()
                    + (status == StudyReviewStatus.REVIEW_REQUIRED
                            ? " needs matching: several plausible cases, conflicting identifiers, or low confidence"
                            : " needs matching: no case accounts for it"));
        }
    }

    private void auditAutomatic(Long caseId, String eventType, String message) {
        audit.logEvent(caseId, eventType, message, null, null, SYSTEM, caseId != null);
    }

    /** A short, non-identifying handle for a study UID in audit text. */
    private static String shortUid(DiscoveredStudyEntity study) {
        String uid = study.getStudyInstanceUid();

        return uid == null ? "?" : uid.length() <= 12 ? uid : "..." + uid.substring(uid.length() - 12);
    }

    /** Cases may be created after the study arrives, so open studies are matched again on later polls. */
    private static boolean needsPeriodicRematch(DiscoveredStudyEntity study) {
        return study.getReviewStatus() == StudyReviewStatus.UNMATCHED
                || study.getReviewStatus() == StudyReviewStatus.DISCOVERED
                || study.getReviewStatus() == StudyReviewStatus.REVIEW_REQUIRED
                || study.getReviewStatus() == StudyReviewStatus.MATCHED;
    }

    private void applyMatch(DiscoveredStudyEntity study, DicomDiscoveryEndpointEntity endpoint, MatchingRules rules) {
        StudyFacts facts = new StudyFacts(
                study.getStudyInstanceUid(), study.getPatientId(), study.getIssuerOfPatientId(), study.getPatientName(),
                study.getPatientBirthDate(), study.getPatientSex(), study.getAccessionNumber(), study.getStudyDate(),
                endpoint.getSiteName());

        MatchResult result = StudyMatcher.match(facts, candidatesFor(study), rules);

        StudyReviewStatus status = result.status();
        boolean duplicate = result.possibleDuplicate();
        java.util.ArrayList<String> evidence = new java.util.ArrayList<>(result.evidence());

        if (hasPossibleDuplicate(study)) {
            duplicate = true;
            evidence.add("DUPLICATE_STUDY: another discovered study shares the accession number, or the same patient on the same day");
        }

        if (duplicate && status == StudyReviewStatus.MATCHED) {
            status = StudyReviewStatus.REVIEW_REQUIRED;
        }

        study.setReviewStatus(status);
        study.setMatchCaseId(result.caseId());
        study.setMatchConfidence(result.confidence());
        study.setMatchEvidence(String.join("\n", evidence));
        study.setPossibleDuplicate(duplicate);
        study.setDemographicMismatch(result.demographicMismatch());
        study.setIdentifierConflict(result.identifierConflict());
    }

    private boolean hasPossibleDuplicate(DiscoveredStudyEntity study) {
        StudyReviewStatus dismissed = StudyReviewStatus.DISMISSED;

        if (notBlank(study.getAccessionNumber())
                && !studies.findByAccessionNumberAndStudyInstanceUidNotAndReviewStatusNot(
                        study.getAccessionNumber().trim(), study.getStudyInstanceUid(), dismissed).isEmpty()) {
            return true;
        }

        return notBlank(study.getPatientId()) && study.getStudyDate() != null
                && !studies.findByPatientIdAndStudyDateAndStudyInstanceUidNotAndReviewStatusNot(
                        study.getPatientId().trim(), study.getStudyDate(), study.getStudyInstanceUid(), dismissed).isEmpty();
    }

    private List<CaseCandidate> candidatesFor(DiscoveredStudyEntity study) {
        Map<Long, CaseRecordEntity> found = new LinkedHashMap<>();
        String active = CaseRecordEntity.DELETION_ACTIVE;

        cases.findByStudyInstanceUidAndDeletionStatus(study.getStudyInstanceUid(), active)
                .forEach(c -> found.put(c.getId(), c));

        if (notBlank(study.getPatientId())) {
            cases.findByPatientIdIgnoreCaseAndDeletionStatus(study.getPatientId().trim(), active)
                    .forEach(c -> found.putIfAbsent(c.getId(), c));
        }

        if (notBlank(study.getAccessionNumber())) {
            cases.findByAccessionNumberIgnoreCaseAndDeletionStatus(study.getAccessionNumber().trim(), active)
                    .forEach(c -> found.putIfAbsent(c.getId(), c));
        }

        if (!notBlank(study.getPatientId()) && notBlank(study.getPatientName()) && study.getPatientBirthDate() != null) {
            String last = study.getPatientName().split("\\^", -1)[0].trim();

            if (!last.isEmpty()) {
                cases.findByPatientLastNameIgnoreCaseAndDateOfBirthAndDeletionStatus(last, study.getPatientBirthDate(), active)
                        .forEach(c -> found.putIfAbsent(c.getId(), c));
            }
        }

        return found.values().stream()
                .filter(c -> c.getPatientStatus() != PatientStatus.CANCELLED)
                .map(c -> new CaseCandidate(
                        c.getId(), c.getPatientId(), c.getPatientLastName(), c.getPatientFirstName(), c.getDateOfBirth(),
                        c.getSex(), c.getAccessionNumber(), c.getStudyInstanceUid(), c.getDateScanned(), c.getSiteName(),
                        c.getPatientStatus()))
                .toList();
    }

    // ------------------------------------------------------------------ events

    private void publishChanges(
            DiscoveredStudyEntity study,
            boolean isNew,
            StudyReviewStatus previousStatus,
            boolean previousMismatch,
            StudyCompleteness previousCompleteness
    ) {
        StudyReviewStatus status = study.getReviewStatus();
        boolean statusChanged = isNew || previousStatus != status;

        if (statusChanged && status == StudyReviewStatus.REVIEW_REQUIRED) {
            publish(study, Kind.NEEDS_REVIEW);
        }

        if (statusChanged && status == StudyReviewStatus.UNMATCHED) {
            publish(study, Kind.UNMATCHED);
        }

        if (statusChanged && status == StudyReviewStatus.MATCHED && study.getCompleteness().isSettled()) {
            publish(study, Kind.READY_TO_CONFIRM);
        }

        if (study.isDemographicMismatch() && !previousMismatch) {
            publish(study, Kind.DEMOGRAPHIC_MISMATCH);
        }

        if (study.getCompleteness() == StudyCompleteness.INCOMPLETE && previousCompleteness != StudyCompleteness.INCOMPLETE) {
            publish(study, Kind.INCOMPLETE_TRANSFER);
        }
    }

    private void publish(DiscoveredStudyEntity study, Kind kind) {
        events.publishEvent(new IncomingStudyEvent(study.getId(), study.getEndpointId(), kind));
    }

    // ------------------------------------------------------------------ helpers

    MatchingRules rulesFor(DicomDiscoveryEndpointEntity endpoint) {
        return ruleRepository.findFirstByEndpointId(endpoint.getId())
                .or(ruleRepository::findFirstByEndpointIdIsNull)
                .map(MatchingRules::from)
                .orElseGet(MatchingRules::defaults);
    }

    static Settings settingsFor(DicomDiscoveryEndpointEntity endpoint) {
        return new Settings(
                Duration.ofSeconds(endpoint.getQuietPeriodSeconds()),
                endpoint.getRequiredStablePolls(),
                Duration.ofHours(endpoint.getMaxStabilizationHours()));
    }

    private static State stateOf(DiscoveredStudyEntity s) {
        return new State(s.getSeriesCount(), s.getInstanceCount(), s.getFirstSeenAt(), s.getLastChangedAt(),
                s.getStablePolls(), s.getCompleteness(), s.getCompletenessBasis());
    }

    private static void applyState(DiscoveredStudyEntity s, State state) {
        s.setSeriesCount(state.seriesCount());
        s.setInstanceCount(state.instanceCount());
        s.setLastChangedAt(state.lastChangedAt());
        s.setStablePolls(state.stablePolls());
        s.setCompleteness(state.completeness());
        s.setCompletenessBasis(state.basis());
    }

    private static boolean identityDiffers(DiscoveredStudyEntity s, DiscoveredStudyData d) {
        return !Objects.equals(s.getPatientId(), d.patientId())
                || !Objects.equals(s.getPatientName(), d.patientName())
                || !Objects.equals(s.getPatientBirthDate(), d.patientBirthDate())
                || !Objects.equals(s.getPatientSex(), d.patientSex())
                || !Objects.equals(s.getAccessionNumber(), d.accessionNumber())
                || !Objects.equals(s.getStudyDate(), d.studyDate());
    }

    private static void copyDescriptive(DiscoveredStudyEntity s, DiscoveredStudyData d) {
        s.setPatientId(d.patientId());
        s.setIssuerOfPatientId(d.issuerOfPatientId());
        s.setPatientName(d.patientName());
        s.setPatientBirthDate(d.patientBirthDate());
        s.setPatientSex(d.patientSex());
        s.setAccessionNumber(d.accessionNumber());
        s.setStudyDate(d.studyDate());
        s.setStudyTime(d.studyTime());
        s.setStudyDescription(d.studyDescription());
        s.setModalities(d.modalities());
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String blankToNull(String value) {
        return notBlank(value) ? value.trim() : null;
    }
}
