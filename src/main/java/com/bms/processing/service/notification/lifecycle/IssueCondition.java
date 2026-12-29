package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.CaseIssueStatus;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.repository.CaseIssueRepository;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * "A case is blocked by an issue" applies while that issue is active and still blocking. The alert's key is
 * {@code ISSUE:issueId}. Resolving the issue, or making it non-blocking, ends the alert; other issues on the same case do not.
 */
@Component
public class IssueCondition implements ConditionCheck {

    private final CaseIssueRepository issues;

    public IssueCondition(CaseIssueRepository issues) {
        this.issues = issues;
    }

    @Override
    public Set<NotificationCategory> categories() {
        return Set.of(NotificationCategory.WORKFLOW_BLOCKER);
    }

    @Override
    public Map<Long, ResolutionReason> ended(List<NotificationEntity> active) {
        Map<Long, ResolutionReason> ended = new HashMap<>();
        Map<Long, CaseIssueEntity> byId = issues.findAllById(active.stream().map(n -> ConditionCheck.idAt(n, 1))
                        .filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(CaseIssueEntity::getId, Function.identity()));

        for (NotificationEntity n : active) {
            Long issueId = ConditionCheck.idAt(n, 1);

            if (issueId == null) {
                continue; // not a key this check understands: stays active
            }

            CaseIssueEntity issue = byId.get(issueId);

            if (issue == null || issue.getStatus() != CaseIssueStatus.ACTIVE || !Boolean.TRUE.equals(issue.getBlocking())) {
                ended.put(n.getId(), ResolutionReason.ISSUE_RESOLVED);
            }
        }

        return ended;
    }
}
