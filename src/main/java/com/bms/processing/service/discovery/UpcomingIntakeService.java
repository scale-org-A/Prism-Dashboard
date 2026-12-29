package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.IntakeState;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.StudyReviewStatus;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.CaseRecordService;
import org.springframework.data.domain.PageRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What the Upcoming page shows: the cases still waiting for images, each with the state its discovered studies put it in,
 * and the studies no case accounts for (they have no case to sit on, so they are rows of their own). This replaces the
 * separate Incoming Studies list: it reads the same discovered studies and makes the same decisions through
 * {@link IncomingStudyService}.
 *
 * Reading needs any application role. Nothing here changes data.
 */
@Service
public class UpcomingIntakeService {

    /**
     * One row. {@code record} is null for a study that needs matching. {@code study} is the study to open for this row (the
     * one that most needs attention) and is null for a case no study refers to.
     */
    public record Item(CaseRecordEntity record, DiscoveredStudyEntity study, List<DiscoveredStudyEntity> studies, IntakeState state) {

        public boolean isStudyOnly() {
            return record == null;
        }

        public String lastName() {
            return record != null ? record.getPatientLastName() : dicomPart(study.getPatientName(), 0);
        }

        public String firstName() {
            return record != null ? record.getPatientFirstName() : dicomPart(study.getPatientName(), 1);
        }

        public String patientId() {
            return record != null ? record.getPatientId() : study.getPatientId();
        }
    }

    /** {@code confirmed} are studies staff already linked (their case may be past Upcoming); {@code dismissed} can be reopened. */
    public record Overview(List<Item> items, Map<IntakeState, Long> counts, List<DiscoveredStudyEntity> dismissed,
                           List<DiscoveredStudyEntity> confirmed) {
    }

    private static final int MAX_STUDIES = 500;
    private static final Set<StudyReviewStatus> UNMATCHED_STATUSES =
            Set.of(StudyReviewStatus.REVIEW_REQUIRED, StudyReviewStatus.UNMATCHED, StudyReviewStatus.DISCOVERED);

    private final CaseRecordService caseRecordService;
    private final DiscoveredStudyRepository studies;

    public UpcomingIntakeService(CaseRecordService caseRecordService, DiscoveredStudyRepository studies) {
        this.caseRecordService = caseRecordService;
        this.studies = studies;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Overview overview() {
        List<CaseRecordEntity> waiting = caseRecordService.findAll().stream()
                .filter(c -> c.getPatientStatus() == PatientStatus.UPCOMING || c.getPatientStatus() == PatientStatus.VERIFYING)
                .toList();

        Map<Long, List<DiscoveredStudyEntity>> byCase = waiting.isEmpty() ? Map.of()
                : studies.findByMatchCaseIdInAndReviewStatusNot(waiting.stream().map(CaseRecordEntity::getId).toList(), StudyReviewStatus.DISMISSED)
                        .stream().collect(Collectors.groupingBy(DiscoveredStudyEntity::getMatchCaseId));

        List<Item> items = new ArrayList<>();

        for (CaseRecordEntity record : waiting) {
            List<DiscoveredStudyEntity> mine = byCase.getOrDefault(record.getId(), List.of());
            items.add(new Item(record, mostInNeedOfAttention(mine), mine, IntakeStates.ofCase(mine)));
        }

        for (DiscoveredStudyEntity study : studies.findByReviewStatusInAndMatchCaseIdIsNullAndCreatedCaseIdIsNullOrderByLastSeenAtDesc(
                UNMATCHED_STATUSES, PageRequest.of(0, MAX_STUDIES))) {
            if (IntakeStates.needsMatching(study)) {
                items.add(new Item(null, study, List.of(study), IntakeState.NEEDS_MATCHING));
            }
        }

        items.sort(Comparator.comparingInt((Item i) -> urgency(i.state())).thenComparing(i -> i.lastName() == null ? "" : i.lastName().toLowerCase()));

        Map<IntakeState, Long> counts = new EnumMap<>(IntakeState.class);

        for (IntakeState state : IntakeState.values()) {
            counts.put(state, items.stream().filter(i -> i.state() == state).count());
        }

        return new Overview(items, counts,
                studies.findByReviewStatusOrderByLastSeenAtDesc(StudyReviewStatus.DISMISSED, PageRequest.of(0, MAX_STUDIES)),
                studies.findByReviewStatusOrderByLastSeenAtDesc(StudyReviewStatus.CONFIRMED, PageRequest.of(0, MAX_STUDIES)));
    }

    /** What staff should look at first: things that need a decision before things that are simply waiting. */
    private static int urgency(IntakeState state) {
        return switch (state) {
            case NEEDS_MATCHING -> 0;
            case PROBLEM -> 1;
            case AWAITING_VERIFICATION -> 2;
            case READY -> 3;
            case AWAITING_IMAGES -> 4;
        };
    }

    /** The study to open from a case row: an unverified or troubled one before a settled one. */
    private static DiscoveredStudyEntity mostInNeedOfAttention(List<DiscoveredStudyEntity> mine) {
        return mine.stream()
                .min(Comparator.comparingInt((DiscoveredStudyEntity s) -> s.isFullyVerified() && s.getReviewStatus() == StudyReviewStatus.CONFIRMED ? 1 : 0)
                        .thenComparing(Comparator.comparing(DiscoveredStudyEntity::getLastSeenAt).reversed()))
                .orElse(null);
    }

    private static String dicomPart(String dicomName, int index) {
        if (dicomName == null || dicomName.isBlank()) {
            return null;
        }

        String[] parts = dicomName.split("\\^", -1);

        return parts.length > index && !parts[index].isBlank() ? parts[index].trim() : null;
    }
}
