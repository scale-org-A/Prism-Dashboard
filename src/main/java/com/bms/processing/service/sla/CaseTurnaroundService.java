package com.bms.processing.service.sla;

import com.bms.processing.entity.CaseBlockedIntervalEntity;
import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.repository.CaseBlockedIntervalRepository;
import com.bms.processing.repository.CaseIssueRepository;
import com.bms.processing.service.sla.BlockedIntervals.IssueFact;
import com.bms.processing.service.sla.BlockedIntervals.Recorded;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * The turnaround of cases (acquired to processed, 30 operating hours, paused while blocked) read from what was recorded: the
 * workflow history, the blocked intervals and the case issues. Nothing is stored here; every answer is computed for the
 * instant asked about, by the pure rules in {@link CaseTurnaround}.
 *
 * Reading needs any application role, like the cases themselves.
 */
@Service
public class CaseTurnaroundService {

    private final CaseHistoryAssembler histories;
    private final CaseIssueRepository issues;
    private final CaseBlockedIntervalRepository intervals;
    private final Clock clock;

    public CaseTurnaroundService(
            CaseHistoryAssembler histories,
            CaseIssueRepository issues,
            CaseBlockedIntervalRepository intervals,
            Clock clock
    ) {
        this.histories = histories;
        this.issues = issues;
        this.intervals = intervals;
        this.clock = clock;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Map<Long, Result> forCases(Collection<CaseRecordEntity> cases) {
        Map<Long, Result> results = new HashMap<>();

        if (cases.isEmpty()) {
            return results;
        }

        Instant now = clock.instant();
        List<Long> ids = cases.stream().map(CaseRecordEntity::getId).toList();
        Map<Long, CaseHistory> history = histories.assemble(cases);
        Map<Long, List<CaseBlockedIntervalEntity>> recorded = intervals.findByCaseRecordIdIn(ids).stream()
                .collect(Collectors.groupingBy(CaseBlockedIntervalEntity::getCaseRecordId));
        Map<Long, List<CaseIssueEntity>> issuesByCase = issues.findByCaseRecordIds(ids).stream()
                .collect(Collectors.groupingBy(i -> i.getCaseRecord().getId()));

        for (CaseRecordEntity c : cases) {
            CaseHistory h = history.get(c.getId());

            List<Recorded> recordedIntervals = recorded.getOrDefault(c.getId(), List.of()).stream()
                    .map(r -> new Recorded(r.getIssueId(), r.getStartedAt(), r.getEndedAt())).toList();
            List<IssueFact> facts = issuesByCase.getOrDefault(c.getId(), List.of()).stream()
                    .map(i -> new IssueFact(i.getId(), Boolean.TRUE.equals(i.getBlocking()), i.getStatus() == CaseIssueStatus.ACTIVE,
                            i.getCreatedAt(), i.getResolvedAt()))
                    .toList();

            results.put(c.getId(), CaseTurnaround.compute(
                    c.getPatientStatus(),
                    h == null ? List.of() : h.transitions(),
                    BlockedIntervals.effective(recordedIntervals, facts, clock.getZone()),
                    now));
        }

        return results;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Result forCase(CaseRecordEntity record) {
        return forCases(List.of(record)).get(record.getId());
    }
}
