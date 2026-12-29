package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.discovery.AcquisitionTransitionPolicy.Decision;
import com.bms.processing.service.discovery.IntakeStates.Verification;
import jakarta.persistence.criteria.Predicate;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;

/**
 * The discovered-study work queue (shown on the Upcoming page) and the staff decisions made in it.
 *
 * Reading needs any application role; deciding needs edit rights (ADMIN/USER). Every decision is audited and none of
 * them can bypass the case workflow: linking goes through {@link CaseRecordService#updateDicomLink} and the
 * Upcoming -> Acquired step through {@link CaseRecordService#markImagesReceived}, so every existing rule (unique study
 * link, pending-deletion protection, completed-case lock) still applies.
 */
@Service
public class IncomingStudyService {

    public enum Queue {
        /** Everything not yet confirmed or dismissed. */
        OPEN,
        MATCHED,
        UNMATCHED,
        POSSIBLE_DUPLICATES,
        DEMOGRAPHIC_MISMATCHES,
        INCOMPLETE_TRANSFERS,
        REVIEW_REQUIRED,
        CONFIRMED,
        DISMISSED
    }

    public record Filter(Queue queue, Long endpointId, String siteName, LocalDate from, LocalDate to, String text) {
        public static Filter of(Queue queue) {
            return new Filter(queue, null, null, null, null, null);
        }
    }

    static final int MIN_NOTE_LENGTH = 5;
    private static final int DEFAULT_LIMIT = 500;

    private final DiscoveredStudyRepository studies;
    private final DicomDiscoveryEndpointRepository endpoints;
    private final CaseRecordRepository cases;
    private final CaseRecordService caseRecordService;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final StudyIngestService ingest;
    private final AcquisitionTransitionPolicy transitionPolicy;
    private final Clock clock;

    /** 10202026 Optional: what the BMS_CACHE relay reported about a study (the service also works without the relay). */
    private com.bms.processing.repository.IntakeRelayArrivalRepository relayArrivals;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRelayArrivals(com.bms.processing.repository.IntakeRelayArrivalRepository relayArrivals) {
        this.relayArrivals = relayArrivals;
    }

    /** How a study reached Prism through the relay: when, from which AE, how many series, and where the lookup stands. Identifiers and counts only. */
    public record Arrival(String sourceAe, java.time.Instant firstReport, java.time.Instant lastReport, int series, int images, int reports,
                          boolean settled, String lookup, String lookupProblem) {
    }

    public IncomingStudyService(
            DiscoveredStudyRepository studies,
            DicomDiscoveryEndpointRepository endpoints,
            CaseRecordRepository cases,
            CaseRecordService caseRecordService,
            AuditEventService audit,
            CurrentUserService currentUser,
            StudyIngestService ingest,
            AcquisitionTransitionPolicy transitionPolicy,
            Clock clock
    ) {
        this.studies = studies;
        this.endpoints = endpoints;
        this.cases = cases;
        this.caseRecordService = caseRecordService;
        this.audit = audit;
        this.currentUser = currentUser;
        this.ingest = ingest;
        this.transitionPolicy = transitionPolicy;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.canRead(authentication)")
    public List<DiscoveredStudyEntity> find(Filter filter) {
        return studies.findAll(specification(filter), PageRequest.of(0, DEFAULT_LIMIT, Sort.by(Sort.Direction.DESC, "lastSeenAt")))
                .getContent();
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Map<Queue, Long> counts() {
        Map<Queue, Long> counts = new EnumMap<>(Queue.class);

        for (Queue queue : Queue.values()) {
            counts.put(queue, studies.count(specification(Filter.of(queue))));
        }

        return counts;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Optional<Arrival> arrivalOf(Long studyId) {
        if (relayArrivals == null || studyId == null) {
            return Optional.empty();
        }

        return relayArrivals.findByDiscoveredStudyId(studyId).map(a -> new Arrival(a.getSourceAe(), a.getFirstEventAt(), a.getLastEventAt(), a.getSeriesCount(),
                a.getInstanceCount(), a.getReports(), a.getState() == com.bms.processing.entity.IntakeRelayArrivalEntity.State.SETTLED, a.getLookupState().name(),
                a.getLastErrorType()));
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Optional<DiscoveredStudyEntity> get(Long id) {
        return studies.findById(id);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<DicomDiscoveryEndpointEntity> endpointsForFilters() {
        return endpoints.findAllByOrderByNameAsc();
    }

    static Specification<DiscoveredStudyEntity> specification(Filter filter) {
        return (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
            Queue queue = filter.queue() == null ? Queue.OPEN : filter.queue();

            var open = cb.not(root.get("reviewStatus").in(StudyReviewStatus.CONFIRMED, StudyReviewStatus.DISMISSED));

            switch (queue) {
                case OPEN -> predicates.add(open);
                case MATCHED -> predicates.add(cb.equal(root.get("reviewStatus"), StudyReviewStatus.MATCHED));
                case UNMATCHED -> predicates.add(cb.equal(root.get("reviewStatus"), StudyReviewStatus.UNMATCHED));
                case REVIEW_REQUIRED -> predicates.add(cb.equal(root.get("reviewStatus"), StudyReviewStatus.REVIEW_REQUIRED));
                case POSSIBLE_DUPLICATES -> {
                    predicates.add(open);
                    predicates.add(cb.isTrue(root.get("possibleDuplicate")));
                }
                case DEMOGRAPHIC_MISMATCHES -> {
                    predicates.add(open);
                    predicates.add(cb.or(cb.isTrue(root.get("demographicMismatch")), cb.isTrue(root.get("identifierConflict"))));
                }
                case INCOMPLETE_TRANSFERS -> {
                    // incomplete is relevant even after the association was confirmed, but not once dismissed
                    predicates.add(cb.notEqual(root.get("reviewStatus"), StudyReviewStatus.DISMISSED));
                    predicates.add(cb.equal(root.get("completeness"), StudyCompleteness.INCOMPLETE));
                }
                case CONFIRMED -> predicates.add(cb.equal(root.get("reviewStatus"), StudyReviewStatus.CONFIRMED));
                case DISMISSED -> predicates.add(cb.equal(root.get("reviewStatus"), StudyReviewStatus.DISMISSED));
            }

            if (filter.endpointId() != null) {
                predicates.add(cb.equal(root.get("endpointId"), filter.endpointId()));
            }

            if (filter.from() != null) {
                predicates.add(cb.greaterThanOrEqualTo(root.get("studyDate"), filter.from()));
            }

            if (filter.to() != null) {
                predicates.add(cb.lessThanOrEqualTo(root.get("studyDate"), filter.to()));
            }

            if (filter.siteName() != null && !filter.siteName().isBlank()) {
                var sub = query.subquery(Long.class);
                var endpoint = sub.from(DicomDiscoveryEndpointEntity.class);
                sub.select(endpoint.get("id")).where(
                        cb.equal(endpoint.get("id"), root.get("endpointId")),
                        cb.equal(cb.lower(endpoint.get("siteName")), filter.siteName().trim().toLowerCase(Locale.ROOT)));
                predicates.add(cb.exists(sub));
            }

            if (filter.text() != null && !filter.text().isBlank()) {
                String like = "%" + filter.text().trim().toLowerCase(Locale.ROOT) + "%";
                predicates.add(cb.or(
                        cb.like(cb.lower(cb.coalesce(root.<String>get("patientId"), "")), like),
                        cb.like(cb.lower(cb.coalesce(root.<String>get("patientName"), "")), like),
                        cb.like(cb.lower(cb.coalesce(root.<String>get("accessionNumber"), "")), like)));
            }

            return cb.and(predicates.toArray(Predicate[]::new));
        };
    }

    // ------------------------------------------------------------------ staff decisions

    /**
     * Links the study to the case and records what the person verified. Does not change the case's workflow status.
     * Identity and association must be confirmed; completeness may be confirmed now or later ({@link #confirmCompleteness}).
     * Confirming completeness of a study the archive has not shown to be settled needs a written reason.
     */
    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity confirmAssociation(
            Long studyId,
            Long caseId,
            String note,
            boolean replaceExistingLink,
            Verification verification,
            String completenessReason
    ) {
        DiscoveredStudyEntity study = requireOpenStudy(studyId);
        CaseRecordEntity record = requireCase(caseId);

        requireVerification(verification, false);

        link(study, record, note, replaceExistingLink, verification, completenessReason);

        return study;
    }

    /**
     * Records that every image of an already confirmed study has arrived. Refused for a study reported incomplete (state
     * that it is complete first, with a reason) and, for one the archive has not shown to be settled, without a written reason.
     */
    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity confirmCompleteness(Long studyId, String reason) {
        DiscoveredStudyEntity study = require(studyId);

        if (study.getReviewStatus() != StudyReviewStatus.CONFIRMED) {
            throw new InvalidWorkflowTransitionException("Confirm the patient and the study first.");
        }

        acceptCompleteness(study, reason);
        study.setVerifiedBy(currentUser.getUsername());
        study.setVerifiedAt(clock.instant());
        studies.save(study);

        audit.logEvent(study.getMatchCaseId(), "INCOMING_STUDY_COMPLETENESS_VERIFIED",
                "Completeness of study #" + studyId + " verified by staff"
                        + (study.getCompleteness().isSettled() ? "" : " (not shown settled by the archive; reason recorded)"),
                null, "VERIFIED", currentUser.getUsername(), study.getMatchCaseId() != null);

        return study;
    }

    /**
     * Makes an Upcoming case from a study no case accounts for. The person decided this is a new patient, so the matcher's
     * caution (existing cases sharing an identifier) does not apply; the study still needs verification before the images can
     * be marked received. One case per study: a study that already produced a case cannot produce another.
     */
    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity createCaseFromStudy(Long studyId) {
        DiscoveredStudyEntity study = requireOpenStudy(studyId);

        if (study.getReviewStatus() == StudyReviewStatus.CONFIRMED || study.getCreatedCaseId() != null) {
            throw new InvalidWorkflowTransitionException("A case already exists for this study.");
        }

        DicomDiscoveryEndpointEntity endpoint = endpoints.findById(study.getEndpointId()).orElse(null);
        CaseRecordEntity draft = StudyCaseFactory.from(study, endpoint).orElseThrow(() -> new InvalidWorkflowTransitionException(
                "The study does not carry a patient surname and an ID or accession number, so a case cannot be made from it. "
                        + "Match it to an existing case, or create the case by hand."));

        draft.setStudyInstanceUid(study.getStudyInstanceUid());
        draft.setDicomLinked(true);

        CaseRecordEntity created = caseRecordService.createUpcomingCase(draft);

        study.setCreatedCaseId(created.getId());
        study.setCaseCreatedBy(currentUser.getUsername());
        study.setCaseAutoCreateBlocked(true);
        study.setMatchCaseId(created.getId());
        study.setMatchConfidence(100);
        study.setReviewStatus(StudyReviewStatus.MATCHED);
        study.setMatchEvidence("CASE_CREATED_FROM_STUDY: a person created this case from the study's metadata.");
        recordReview(study, null);
        studies.save(study);

        audit.logEvent(created.getId(), "CASE_CREATED_FROM_STUDY",
                "Upcoming case created by staff from discovered study #" + studyId + "; identity, study association and image "
                        + "completeness still need verification",
                null, null, currentUser.getUsername(), true);

        return study;
    }

    /**
     * Links the study and moves the case Upcoming/Verifying -> Acquired in ONE transaction: if the transition is
     * refused, the link is not kept either.
     */
    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity confirmAndMarkAcquired(
            Long studyId,
            Long caseId,
            String note,
            boolean replaceExistingLink,
            String unsettledOverrideReason,
            Verification verification
    ) {
        DiscoveredStudyEntity study = requireOpenStudy(studyId);
        CaseRecordEntity record = requireCase(caseId);

        // marking received is where completeness matters, so all three confirmations are needed here
        requireVerification(verification, true);

        Decision decision = transitionPolicy.evaluate(study, record, unsettledOverrideReason);

        if (!decision.allowed()) {
            throw new InvalidWorkflowTransitionException(decision.refusal());
        }

        CaseRecordEntity linked = link(study, record, note, replaceExistingLink, verification, unsettledOverrideReason);
        caseRecordService.markImagesReceived(linked);

        audit.logEvent(caseId, "INCOMING_STUDY_ACQUIRED",
                "Case marked acquired from incoming study #" + studyId
                        + (study.getCompleteness().isSettled() ? "" : " (completeness not confirmed; reason recorded)"),
                null, "ACQUIRED", currentUser.getUsername(), true);

        return study;
    }

    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity dismiss(Long studyId, String reason) {
        DiscoveredStudyEntity study = require(studyId);
        String text = requireText(reason, "A reason is required to dismiss a study.");

        if (study.getReviewStatus() == StudyReviewStatus.CONFIRMED) {
            throw new InvalidWorkflowTransitionException("A confirmed study cannot be dismissed. Unlink it from the case first.");
        }

        study.setReviewStatus(StudyReviewStatus.DISMISSED);
        study.setMatchCaseId(null);
        recordReview(study, text);

        audit.logEvent(null, "INCOMING_STUDY_DISMISSED", "Incoming study #" + studyId + " dismissed", null, null,
                currentUser.getUsername(), false);

        return studies.save(study);
    }

    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity reopen(Long studyId) {
        DiscoveredStudyEntity study = require(studyId);

        if (study.getReviewStatus() != StudyReviewStatus.DISMISSED) {
            throw new InvalidWorkflowTransitionException("Only a dismissed study can be reopened.");
        }

        study.setReviewStatus(StudyReviewStatus.DISCOVERED);
        recordReview(study, null);

        DicomDiscoveryEndpointEntity endpoint = endpoints.findById(study.getEndpointId()).orElse(null);

        audit.logEvent(null, "INCOMING_STUDY_REOPENED", "Incoming study #" + studyId + " reopened", null, null,
                currentUser.getUsername(), false);

        return endpoint == null ? studies.save(study) : ingest.rematch(study, endpoint);
    }

    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity rematch(Long studyId) {
        DiscoveredStudyEntity study = require(studyId);
        DicomDiscoveryEndpointEntity endpoint = endpoints.findById(study.getEndpointId())
                .orElseThrow(() -> new InvalidWorkflowTransitionException("The archive endpoint no longer exists."));

        return ingest.rematch(study, endpoint);
    }

    /** A person states that every image has arrived. Recorded with their name and reason; revoked automatically if more images appear. */
    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity attestComplete(Long studyId, String reason) {
        DiscoveredStudyEntity study = require(studyId);
        String text = requireText(reason, "A reason is required to state that a study is complete.");

        study.setCompleteness(StudyCompleteness.ATTESTED);
        study.setCompletenessBasis("Staff stated this study is complete: " + text);
        study.setCompletenessSetBy(currentUser.getUsername());
        study.setCompletenessSetAt(clock.instant());

        audit.logEvent(null, "INCOMING_STUDY_COMPLETENESS_ATTESTED",
                "Completeness of incoming study #" + studyId + " stated by staff", null, "ATTESTED",
                currentUser.getUsername(), false);

        return studies.save(study);
    }

    @Transactional
    @PreAuthorize("@access.canEdit(authentication)")
    public DiscoveredStudyEntity markIncomplete(Long studyId, String reason) {
        DiscoveredStudyEntity study = require(studyId);
        String text = requireText(reason, "A reason is required to mark a study incomplete.");

        study.setCompleteness(StudyCompleteness.INCOMPLETE);
        study.setCompletenessBasis("Staff marked this study incomplete: " + text);
        study.setCompletenessSetBy(currentUser.getUsername());
        study.setCompletenessSetAt(clock.instant());

        audit.logEvent(null, "INCOMING_STUDY_MARKED_INCOMPLETE",
                "Incoming study #" + studyId + " marked incomplete by staff", null, "INCOMPLETE",
                currentUser.getUsername(), false);

        return studies.save(study);
    }

    // ------------------------------------------------------------------ internals

    private static void requireVerification(Verification verification, boolean completenessRequired) {
        IntakeStates.checkSubmitted(verification, completenessRequired).ifPresent(reason -> {
            throw new InvalidWorkflowTransitionException(reason);
        });
    }

    /** Completeness is accepted for a settled study, and for any other only with a written reason; never for one reported incomplete. */
    private void acceptCompleteness(DiscoveredStudyEntity study, String reason) {
        if (study.getCompleteness() == StudyCompleteness.INCOMPLETE) {
            throw new InvalidWorkflowTransitionException("This study is reported incomplete. Wait for the remaining images, or state "
                    + "that it is complete (with a reason), before confirming completeness.");
        }

        if (!study.getCompleteness().isSettled()) {
            String text = reason == null ? "" : reason.trim();

            if (text.length() < StaffConfirmedTransitionPolicy.MIN_REASON_LENGTH) {
                throw new InvalidWorkflowTransitionException("The archive has not shown this study to be complete ("
                        + study.getCompleteness() + "). Enter a reason of at least " + StaffConfirmedTransitionPolicy.MIN_REASON_LENGTH
                        + " characters to confirm it anyway.");
            }

            study.setVerificationNote(text);
        }

        study.setCompletenessVerified(true);
    }

    private CaseRecordEntity link(
            DiscoveredStudyEntity study,
            CaseRecordEntity record,
            String note,
            boolean replaceExistingLink,
            Verification verification,
            String completenessReason
    ) {
        caseRecordService.requireActiveCase(record.getId());

        String existing = record.getStudyInstanceUid();
        boolean linkedToOther = existing != null && !existing.isBlank() && !existing.equals(study.getStudyInstanceUid());

        if (linkedToOther && !replaceExistingLink) {
            throw new InvalidWorkflowTransitionException(
                    "This case is already linked to a different study. Confirm that you want to replace that link, "
                            + "or check whether this study is a duplicate.");
        }

        boolean conflicts = study.isIdentifierConflict() || study.isDemographicMismatch() || study.isPossibleDuplicate() || linkedToOther;

        if (conflicts && (note == null || note.trim().length() < MIN_NOTE_LENGTH)) {
            throw new InvalidWorkflowTransitionException(
                    "Conflicts or possible duplicates were reported for this study. Record why you are confirming it anyway.");
        }

        String accession = study.getAccessionNumber() != null && !study.getAccessionNumber().isBlank()
                ? study.getAccessionNumber() : record.getAccessionNumber();

        // Goes through the existing rules: unique study per case, no pending-deletion or completed-case edits.
        CaseRecordEntity linked = caseRecordService.updateDicomLink(record, study.getStudyInstanceUid(), accession);

        study.setReviewStatus(StudyReviewStatus.CONFIRMED);
        study.setMatchCaseId(record.getId());
        recordReview(study, note);

        // what the person verified, recorded on the study: the Mark Received gate reads these
        study.setIdentityVerified(true);
        study.setAssociationVerified(true);
        study.setCompletenessVerified(false);
        study.setVerificationNote(null);

        if (verification.completeness()) {
            acceptCompleteness(study, completenessReason);
        }

        study.setVerifiedBy(currentUser.getUsername());
        study.setVerifiedAt(clock.instant());
        studies.save(study);

        audit.logEvent(record.getId(), "INCOMING_STUDY_CONFIRMED",
                "Incoming study #" + study.getId() + " confirmed and linked to this case; patient and study association verified"
                        + (study.isCompletenessVerified() ? ", image completeness verified" : ", image completeness not yet verified")
                        + (conflicts ? "; confirmed despite reported conflicts (reason recorded)" : ""),
                existing, "LINKED", currentUser.getUsername(), true);

        return linked;
    }

    private DiscoveredStudyEntity require(Long id) {
        return studies.findById(id).orElseThrow(() -> new InvalidWorkflowTransitionException("Study not found."));
    }

    private DiscoveredStudyEntity requireOpenStudy(Long id) {
        DiscoveredStudyEntity study = require(id);

        if (study.getReviewStatus() == StudyReviewStatus.DISMISSED) {
            throw new InvalidWorkflowTransitionException("This study was dismissed. Reopen it first.");
        }

        return study;
    }

    private CaseRecordEntity requireCase(Long caseId) {
        if (caseId == null) {
            throw new InvalidWorkflowTransitionException("Choose the case this study belongs to.");
        }

        return cases.findById(caseId).orElseThrow(() -> new InvalidWorkflowTransitionException("Patient not found."));
    }

    private void recordReview(DiscoveredStudyEntity study, String note) {
        Instant now = clock.instant();

        study.setReviewedBy(currentUser.getUsername());
        study.setReviewedAt(now);
        study.setReviewNote(note == null || note.isBlank() ? null : note.trim());
    }

    private static String requireText(String value, String message) {
        if (value == null || value.trim().length() < MIN_NOTE_LENGTH) {
            throw new InvalidWorkflowTransitionException(message);
        }

        return value.trim();
    }
}
