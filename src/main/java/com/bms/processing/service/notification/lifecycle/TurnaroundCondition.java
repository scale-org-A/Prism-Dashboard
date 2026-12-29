package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.sla.CaseTurnaround.Phase;
import com.bms.processing.service.sla.CaseTurnaround.Result;
import com.bms.processing.service.sla.CaseTurnaroundService;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * "A case has exceeded its processing turnaround" applies only while the case is still being processed (ACQUIRED or
 * PROCESSING), its deadline is the one the alert was raised for, and it is past that deadline and not paused by a blocking
 * issue. It ends when the case is processed, completed or otherwise leaves processing, or when the clock no longer says overdue.
 * A case whose clock cannot be judged keeps its alert.
 *
 * The alert's key is {@code TURNAROUND:caseId:deadlineEpochSeconds[:cycle]}.
 */
@Component
public class TurnaroundCondition implements ConditionCheck {

    private final CaseRecordRepository cases;
    private final CaseTurnaroundService turnaround;

    public TurnaroundCondition(CaseRecordRepository cases, CaseTurnaroundService turnaround) {
        this.cases = cases;
        this.turnaround = turnaround;
    }

    @Override
    public Set<NotificationCategory> categories() {
        return Set.of(NotificationCategory.TURNAROUND_EXCEEDED, NotificationCategory.TURNAROUND_APPROACHING);
    }

    /** Why a case that is no longer in processing ended its alert. */
    public static ResolutionReason reasonFor(PatientStatus status) {
        if (status == PatientStatus.PROCESSED) {
            return ResolutionReason.CASE_PROCESSED;
        }

        return status == PatientStatus.COMPLETED ? ResolutionReason.CASE_COMPLETED : ResolutionReason.CASE_LEFT_PROCESSING;
    }

    public static boolean inProcessing(PatientStatus status) {
        return status == PatientStatus.ACQUIRED || status == PatientStatus.PROCESSING;
    }

    @Override
    public Map<Long, ResolutionReason> ended(List<NotificationEntity> active) {
        Map<Long, ResolutionReason> ended = new HashMap<>();
        Map<Long, CaseRecordEntity> byId = cases.findAllById(active.stream().map(NotificationEntity::getCaseRecordId)
                        .filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(CaseRecordEntity::getId, Function.identity()));

        List<CaseRecordEntity> stillProcessing = new ArrayList<>();

        for (NotificationEntity n : active) {
            CaseRecordEntity c = n.getCaseRecordId() == null ? null : byId.get(n.getCaseRecordId());

            if (n.getCaseRecordId() == null) {
                continue; // not about a case: cannot be judged
            }

            if (c == null || c.isPendingDeletion()) {
                ended.put(n.getId(), ResolutionReason.CASE_LEFT_PROCESSING);
            } else if (!inProcessing(c.getPatientStatus())) {
                ended.put(n.getId(), reasonFor(c.getPatientStatus()));
            } else if (!stillProcessing.contains(c)) {
                stillProcessing.add(c);
            }
        }

        if (stillProcessing.isEmpty()) {
            return ended;
        }

        Map<Long, Result> results = SystemSecurity.run(() -> turnaround.forCases(stillProcessing));

        for (NotificationEntity n : active) {
            Result r = results.get(n.getCaseRecordId());

            if (r == null || ended.containsKey(n.getId()) || r.phase() == Phase.UNKNOWN) {
                continue;
            }

            Long alertDeadline = ConditionCheck.idAt(n, 2);

            if (n.getCategory() == NotificationCategory.TURNAROUND_APPROACHING) {
                // a warning ends when the deadline is reached (the exceeded notice takes over) or the case has a new deadline
                if (r.overdue()) {
                    ended.put(n.getId(), ResolutionReason.CONDITION_ENDED);
                } else if (alertDeadline != null && r.deadline() != null && r.deadline().getEpochSecond() != alertDeadline) {
                    ended.put(n.getId(), ResolutionReason.DEADLINE_CHANGED);
                }

                continue;
            }

            if (!r.overdue()) {
                ended.put(n.getId(), ResolutionReason.TURNAROUND_CLEARED);
            } else if (alertDeadline != null && r.deadline() != null && r.deadline().getEpochSecond() != alertDeadline) {
                ended.put(n.getId(), ResolutionReason.DEADLINE_CHANGED);
            }
        }

        return ended;
    }
}
