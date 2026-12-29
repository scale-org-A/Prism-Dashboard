package com.bms.processing.service.task;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.CaseAssignmentEntity;
import com.bms.processing.entity.CaseAssignmentEventEntity;
import com.bms.processing.model.OwningTeam;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.CaseAssignmentEventRepository;
import com.bms.processing.repository.CaseAssignmentRepository;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.DomainEvents.CaseStatusChanged;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Keeps the individual assignment of a case consistent with the organization that is responsible for it.
 *
 * The responsible organization comes from the workflow status ({@link OwningTeam}); the person doing the work is a row in
 * {@code case_assignment} tagged with the team they worked for. This class reacts to every status change, whichever code
 * path made it:
 * <ul>
 *   <li>When responsibility passes to the other organization (for example PROCESSING to PROCESSED: Prism to BMS) the
 *       assignment is removed, so the next team starts unassigned, and the hand-over is written to the ownership history
 *       with the person who held it, and to the audit trail.</li>
 *   <li>When a Prism user marks images received or moves a case into Processing, that user becomes the operator.</li>
 * </ul>
 * It runs after the status change has committed, in its own transaction, on the thread of the person who made the change
 * (their identity decides the operator). A failure is logged by type and never undoes the status change; readers also ignore
 * an assignment whose team no longer owns the case, so a missed clean-up cannot show the wrong person.
 */
@Component
public class CaseTeamOwnership {

    private static final Logger log = LoggerFactory.getLogger(CaseTeamOwnership.class);

    static final String ASSIGNED = "ASSIGNED";
    static final String AUTO_ASSIGNED = "AUTO_ASSIGNED";
    static final String RELEASED = "RELEASED";
    static final String TEAM_TRANSFER = "TEAM_TRANSFER";

    /** Someone who can be an operator: the stable id and the name shown. */
    record Person(String id, String name) {
    }

    private final CaseAssignmentRepository assignments;
    private final CaseAssignmentEventRepository history;
    private final AppUserRepository users;
    private final CaseRecordRepository cases;
    private final CurrentUserService currentUser;
    private final AuditEventService audit;
    private final TransactionTemplate separateTransaction;
    private final Clock clock;

    public CaseTeamOwnership(
            CaseAssignmentRepository assignments,
            CaseAssignmentEventRepository history,
            AppUserRepository users,
            CaseRecordRepository cases,
            CurrentUserService currentUser,
            AuditEventService audit,
            PlatformTransactionManager transactionManager,
            Clock clock
    ) {
        this.assignments = assignments;
        this.history = history;
        this.users = users;
        this.cases = cases;
        this.currentUser = currentUser;
        this.audit = audit;
        this.clock = clock;
        this.separateTransaction = new TransactionTemplate(transactionManager);
        this.separateTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    // ------------------------------------------------------------------ who may do what

    /** Whether the signed-in person may assign the case while {@code team} is responsible for it: that team's staff, or an administrator. */
    public boolean mayAssign(OwningTeam team) {
        if (team == null) {
            return false;
        }

        if (currentUser.isAdmin()) {
            return true;
        }

        return team == OwningTeam.PRISM ? currentUser.isPrism() && currentUser.canEdit() : currentUser.isBms();
    }

    /** Whether a directory user belongs to the team (its group or role). */
    public static boolean isMember(AppUserEntity user, OwningTeam team) {
        return user != null && team != null && (user.inGroup(team.groupName()) || user.hasRole(team.groupName()));
    }

    /** Whether the user can be given the case: a team member, and for Prism also someone who may work cases. */
    public static boolean canBeAssigned(AppUserEntity user, OwningTeam team) {
        return user != null && user.isActive() && isMember(user, team)
                && (team == OwningTeam.BMS || user.hasRole("ADMIN") || user.hasRole("USER"));
    }

    List<AppUserEntity> candidates(OwningTeam team) {
        return users.findByActiveTrueOrderByDisplayNameAscUsernameAsc().stream().filter(u -> canBeAssigned(u, team)).toList();
    }

    // ------------------------------------------------------------------ reading

    /** The assignment, only while it belongs to the team that is responsible for the case now. */
    Optional<CaseAssignmentEntity> operatorOf(Long caseId) {
        Optional<OwningTeam> team = cases.findById(caseId).flatMap(c -> OwningTeam.forStatus(c.getPatientStatus()));

        return assignments.findByCaseRecordId(caseId).filter(a -> team.isPresent() && a.getTeam() == team.get());
    }

    // ------------------------------------------------------------------ reacting to status changes

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onStatusChanged(CaseStatusChanged event) {
        try {
            separateTransaction.executeWithoutResult(status -> follow(event));
        } catch (RuntimeException ex) {
            log.warn("Case ownership could not follow a status change ({})", ex.getClass().getSimpleName());
        }
    }

    private void follow(CaseStatusChanged event) {
        // the same row lock a manual assignment takes, so the two cannot interleave
        if (cases.findByIdForUpdate(event.caseId()).isEmpty()) {
            return;
        }

        OwningTeam before = OwningTeam.forStatus(event.from()).orElse(null);
        OwningTeam after = OwningTeam.forStatus(event.to()).orElse(null);
        CaseAssignmentEntity current = assignments.findByCaseRecordId(event.caseId()).orElse(null);

        boolean stale = current != null && current.getTeam() != after;

        if (before != after || stale) {
            handOver(event.caseId(), current != null ? current.getTeam() : before, after, current);
            current = null;
        }

        if (after == OwningTeam.PRISM && OwningTeam.pickOperator(event.from(), event.to())
                && currentUser.isPrism() && currentUser.canEdit()) {
            autoAssign(event, current);
        }
    }

    /** Responsibility passes to {@code to}: whoever held the case for the old team is cleared, and the hand-over is recorded. */
    private void handOver(Long caseId, OwningTeam from, OwningTeam to, CaseAssignmentEntity held) {
        CaseAssignmentEventEntity entry = new CaseAssignmentEventEntity();

        entry.setCaseRecordId(caseId);
        entry.setEventType(TEAM_TRANSFER);
        entry.setFromTeam(from);
        entry.setToTeam(to);
        entry.setFromUserId(held == null ? null : held.getOwnerUserId());
        entry.setFromName(held == null ? null : held.getOwnerName());
        entry.setActor(currentUser.getUsername());
        entry.setNote(to == null ? "No team is responsible for the case any more" : "Responsibility passed to " + to.label());
        entry.setCreatedAt(clock.instant());
        history.save(entry);

        audit.logEvent(caseId, "CASE_TEAM_TRANSFERRED",
                (to == null ? "No team is responsible for the case any more" : "Responsibility passed from "
                        + (from == null ? "no team" : from.label()) + " to " + to.label())
                        + (held == null ? "" : "; the assignment of " + held.getOwnerName() + " was cleared"),
                from == null ? null : from.name(), to == null ? null : to.name(), currentUser.getUsername(), true);

        if (held != null) {
            assignments.delete(held);
            assignments.flush();
        }
    }

    private void autoAssign(CaseStatusChanged event, CaseAssignmentEntity current) {
        Person me = person(currentUser.getActorId());

        if (current != null && current.getOwnerUserId().equals(me.id())) {
            return;
        }

        String why = event.to() == PatientStatus.ACQUIRED ? "Images marked received" : "Moved into Processing";

        write(event.caseId(), OwningTeam.PRISM, me, current, AUTO_ASSIGNED, why);
    }

    private Person person(String actorId) {
        return new Person(actorId, users.findBySubject(actorId).map(AppUserEntity::label).orElseGet(currentUser::getUsername));
    }

    // ------------------------------------------------------------------ writing (shared with manual assignment)

    /**
     * Makes {@code target} the operator for {@code team}, or releases the case when {@code target} is null. Writes the history
     * row and the audit line. {@code existing} is the row to replace, whatever team it carries.
     *
     * @return the saved assignment, or null when released
     */
    CaseAssignmentEntity write(Long caseId, OwningTeam team, Person target, CaseAssignmentEntity existing, String type, String note) {
        boolean validBefore = existing != null && existing.getTeam() == team;

        CaseAssignmentEventEntity entry = new CaseAssignmentEventEntity();

        entry.setCaseRecordId(caseId);
        entry.setEventType(type);
        entry.setFromTeam(team);
        entry.setToTeam(team);
        entry.setFromUserId(validBefore ? existing.getOwnerUserId() : null);
        entry.setFromName(validBefore ? existing.getOwnerName() : null);
        entry.setToUserId(target == null ? null : target.id());
        entry.setToName(target == null ? null : target.name());
        entry.setActor(currentUser.getUsername());
        entry.setNote(note == null || note.isBlank() ? null : note.trim());
        entry.setCreatedAt(clock.instant());
        history.save(entry);

        String by = currentUser.getUsername();

        audit.logEvent(caseId, target == null ? "CASE_OWNER_RELEASED" : "CASE_ASSIGNED",
                target == null ? "Case released by " + by
                        : "Case assigned to " + target.name() + (AUTO_ASSIGNED.equals(type) ? " automatically (" + note.toLowerCase() + ")" : " by " + by),
                validBefore ? existing.getOwnerName() : null, target == null ? null : target.name(), by, true);

        if (target == null) {
            if (existing != null) {
                assignments.delete(existing);
            }

            return null;
        }

        CaseAssignmentEntity row = existing != null ? existing : new CaseAssignmentEntity();

        row.setCaseRecordId(caseId);
        row.setOwnerUserId(target.id());
        row.setOwnerName(target.name());
        row.setTeam(team);
        row.setAssignedAt(clock.instant());
        row.setAssignedBy(by);

        return assignments.saveAndFlush(row);
    }
}
