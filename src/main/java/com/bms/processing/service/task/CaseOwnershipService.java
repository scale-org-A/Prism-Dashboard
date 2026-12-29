package com.bms.processing.service.task;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseAssignmentEventEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.OwningTeam;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentEventRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.InvalidWorkflowTransitionException;
import com.bms.processing.service.task.TaskEvents.CaseAssigned;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Who is responsible for a case. Two parts, kept apart from the case record (see {@link CaseAssignmentEntity}):
 *
 * <ul>
 *   <li>The responsible ORGANIZATION (Prism or BMS), which follows from the workflow status and is never edited
 *       ({@link OwningTeam}).</li>
 *   <li>The individual OPERATOR, at most one, who must belong to that organization. It starts empty, is filled when a Prism user
 *       marks images received or moves the case into Processing ({@link CaseTeamOwnership}), and can be changed by hand. It is
 *       cleared when responsibility passes to the other organization; the BMS operator stays empty until someone assigns one.</li>
 * </ul>
 *
 * Rules for assigning by hand:
 * <ul>
 *   <li>Only staff of the organization that is responsible now (Prism staff who edit cases, or BMS), or an administrator, may
 *       assign, reassign or release.</li>
 *   <li>A case with no operator can be taken or handed out by any of them; a case with an operator can be reassigned or released
 *       only by that operator or an administrator.</li>
 *   <li>The new operator must be a known, active member of the responsible organization (for Prism, one who can work cases).</li>
 *   <li>A pending-deletion or cancelled case cannot be assigned. Every change is recorded with who made it, and shows on the
 *       case timeline.</li>
 * </ul>
 */
@Service
public class CaseOwnershipService {

    private final CaseAssignmentRepository assignments;
    private final CaseAssignmentEventRepository history;
    private final AppUserRepository users;
    private final CaseRecordRepository cases;
    private final CaseRecordService caseRecordService;
    private final CaseTeamOwnership teams;
    private final CurrentUserService currentUser;
    private final ApplicationEventPublisher publisher;

    public CaseOwnershipService(
            CaseAssignmentRepository assignments,
            CaseAssignmentEventRepository history,
            AppUserRepository users,
            CaseRecordRepository cases,
            CaseRecordService caseRecordService,
            CaseTeamOwnership teams,
            CurrentUserService currentUser,
            ApplicationEventPublisher publisher
    ) {
        this.assignments = assignments;
        this.history = history;
        this.users = users;
        this.cases = cases;
        this.caseRecordService = caseRecordService;
        this.teams = teams;
        this.currentUser = currentUser;
        this.publisher = publisher;
    }

    /** The organization responsible for the case now, from its workflow status; empty for a cancelled case. */
    @PreAuthorize("@access.canRead(authentication)")
    public Optional<OwningTeam> teamOf(Long caseId) {
        return cases.findById(caseId).flatMap(c -> OwningTeam.forStatus(c.getPatientStatus()));
    }

    /** The individual operator, if there is one for the team that is responsible now. */
    @PreAuthorize("@access.canRead(authentication)")
    public Optional<CaseAssignmentEntity> ownerOf(Long caseId) {
        return teams.operatorOf(caseId);
    }

    @PreAuthorize("@access.canRead(authentication)")
    public Map<Long, CaseAssignmentEntity> ownersOf(Collection<Long> caseIds) {
        return caseIds.isEmpty() ? Map.of()
                : current(assignments.findByCaseRecordIdIn(caseIds)).stream()
                        .collect(Collectors.toMap(CaseAssignmentEntity::getCaseRecordId, Function.identity()));
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseAssignmentEntity> ownedBy(String ownerUserId) {
        return current(assignments.findByOwnerUserId(ownerUserId));
    }

    /** Drops assignments whose team no longer owns the case (a hand-over that has not been cleaned up yet). */
    private List<CaseAssignmentEntity> current(List<CaseAssignmentEntity> rows) {
        Map<Long, OwningTeam> owning = cases.findAllById(rows.stream().map(CaseAssignmentEntity::getCaseRecordId).toList()).stream()
                .filter(c -> OwningTeam.forStatus(c.getPatientStatus()).isPresent())
                .collect(Collectors.toMap(CaseRecordEntity::getId, c -> OwningTeam.forStatus(c.getPatientStatus()).orElseThrow()));

        return rows.stream().filter(a -> a.getTeam() == owning.get(a.getCaseRecordId())).toList();
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<CaseAssignmentEventEntity> historyOf(Long caseId) {
        return history.findByCaseRecordIdOrderByCreatedAtDescIdDesc(caseId);
    }

    /** People who can be given the case now: active members of the responsible organization. */
    @PreAuthorize("@access.canRead(authentication)")
    public List<AppUserEntity> assignableUsers(Long caseId) {
        return teamOf(caseId).map(teams::candidates).orElse(List.of());
    }

    /** Whether the signed-in person may assign this case now (a courtesy for the screen; {@link #assign} decides). */
    @PreAuthorize("@access.canRead(authentication)")
    public boolean mayAssign(Long caseId) {
        return teamOf(caseId).map(teams::mayAssign).orElse(false);
    }

    /** Assigns the case to the given user, or releases it when {@code newOwnerUserId} is null. */
    @Transactional
    @PreAuthorize("@access.canAssignCases(authentication)")
    public Optional<CaseAssignmentEntity> assign(Long caseId, String newOwnerUserId, String note) {
        caseRecordService.requireActiveCase(caseId);

        CaseRecordEntity record = cases.findByIdForUpdate(caseId).orElseThrow(() -> new InvalidWorkflowTransitionException("Patient not found."));
        OwningTeam team = OwningTeam.forStatus(record.getPatientStatus())
                .orElseThrow(() -> new InvalidWorkflowTransitionException("A cancelled case has no responsible team."));

        if (!teams.mayAssign(team)) {
            throw new InvalidWorkflowTransitionException(
                    "Only " + team.label() + " staff or an administrator can assign this case while " + team.label() + " is responsible for it.");
        }

        CaseAssignmentEntity existing = assignments.findByCaseRecordId(caseId).orElse(null);
        // a row left by the other team is not an operator of this one; it is replaced, not respected
        CaseAssignmentEntity current = existing != null && existing.getTeam() == team ? existing : null;
        String actor = currentUser.getActorId();

        if (current != null && !currentUser.isAdmin() && !actor.equals(current.getOwnerUserId())) {
            throw new InvalidWorkflowTransitionException(
                    "This case is assigned to " + current.getOwnerName() + ". Only the assigned person or an administrator can reassign it.");
        }

        boolean release = newOwnerUserId == null || newOwnerUserId.isBlank();

        if (release && current == null) {
            return Optional.empty();
        }

        AppUserEntity target = null;

        if (!release) {
            target = users.findBySubject(newOwnerUserId)
                    .filter(AppUserEntity::isActive)
                    .orElseThrow(() -> new InvalidWorkflowTransitionException(
                            "That person is not a known user. They appear here after their first sign-in."));

            if (!CaseTeamOwnership.isMember(target, team)) {
                throw new InvalidWorkflowTransitionException(target.label() + " is not a member of " + team.label()
                        + ". While " + team.label() + " is responsible for the case, only " + team.label() + " people can be assigned.");
            }

            if (!CaseTeamOwnership.canBeAssigned(target, team)) {
                throw new InvalidWorkflowTransitionException(target.label() + " cannot work cases (read-only account).");
            }

            if (current != null && current.getOwnerUserId().equals(target.getSubject())) {
                return Optional.of(current);
            }
        }

        CaseAssignmentEntity saved = teams.write(caseId, team,
                target == null ? null : new CaseTeamOwnership.Person(target.getSubject(), target.label()),
                existing, release ? CaseTeamOwnership.RELEASED : CaseTeamOwnership.ASSIGNED, note);

        if (saved == null) {
            return Optional.empty();
        }

        publisher.publishEvent(new CaseAssigned(caseId, target.getSubject(), actor));

        return Optional.of(saved);
    }
}
