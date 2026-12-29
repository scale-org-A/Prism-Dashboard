package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.RecipientGroupEntity;
import com.bms.processing.entity.RecipientRefEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.RecipientGroupRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Reusable, named recipient groups ("Prism leads", "BMS billing"). A group lists recipients the same way a rule does; a rule that
 * names the group reaches whoever is in it when the event happens, so changing the group changes every rule that uses it. Every
 * method needs {@code canManageAutomation}. A group cannot contain another group, and a group that rules use cannot be deleted or
 * switched off until they are moved to another group in the same step.
 */
@Service
public class RecipientGroupService {

    static final Set<String> ROLES = Set.of("ADMIN", "USER", "VIEWER");
    static final Pattern GROUP_NAME = Pattern.compile("^[A-Z0-9_/-]{1,60}$");

    public record Row(RecipientGroupEntity group, List<RecipientRef> members, long rules) {
    }

    public record Draft(Long id, String name, String description, boolean active, List<RecipientRef> members) {
    }

    private final RecipientGroupRepository groups;
    private final RecipientRefRepository refs;
    private final NotificationRuleRepository rules;
    private final AppUserRepository users;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public RecipientGroupService(RecipientGroupRepository groups, RecipientRefRepository refs, NotificationRuleRepository rules,
                                 AppUserRepository users, AuditEventService audit, CurrentUserService currentUser, Clock clock) {
        this.groups = groups;
        this.refs = refs;
        this.rules = rules;
        this.users = users;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<Row> list() {
        List<RecipientGroupEntity> all = groups.findAllByOrderByNameAsc();
        Map<Long, List<RecipientRefEntity>> members = refs.findByOwnerTypeAndOwnerIdIn(Owner.GROUP, all.stream().map(RecipientGroupEntity::getId).toList())
                .stream().collect(Collectors.groupingBy(RecipientRefEntity::getOwnerId));

        return all.stream().map(g -> new Row(g, members.getOrDefault(g.getId(), List.of()).stream().map(RecipientRef::of).toList(),
                ownersOf(g.getId()).size())).toList();
    }

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public Optional<Row> get(Long id) {
        return groups.findById(id).map(g -> new Row(g, refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.GROUP, id).stream().map(RecipientRef::of).toList(),
                ownersOf(id).size()));
    }

    /** The names of the rules (and escalations) that name a group. */
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<String> usedBy(Long groupId) {
        return ownersOf(groupId);
    }

    @PreAuthorize("@access.canManageAutomation(authentication)")
    public List<String> validate(Draft draft) {
        List<String> problems = new ArrayList<>();
        String name = draft.name() == null ? "" : draft.name().trim();

        if (name.isEmpty()) {
            problems.add("Give the group a name.");
        } else if (name.length() > 100) {
            problems.add("The name is longer than 100 characters.");
        } else {
            groups.findByNameIgnoreCase(name).filter(g -> !g.getId().equals(draft.id()))
                    .ifPresent(g -> problems.add("Another group is already called \"" + name + "\"."));
        }

        if (draft.description() != null && draft.description().length() > 500) {
            problems.add("The description is longer than 500 characters.");
        }

        problems.addAll(RecipientValidation.problems(draft.members(), users, groups, false));

        return problems;
    }

    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public RecipientGroupEntity save(Draft draft) {
        List<String> problems = validate(draft);

        if (!problems.isEmpty()) {
            throw new AutomationValidationException(problems);
        }

        boolean isNew = draft.id() == null;
        RecipientGroupEntity g = isNew ? new RecipientGroupEntity()
                : groups.findById(draft.id()).orElseThrow(() -> new IllegalArgumentException("That group no longer exists."));

        if (!isNew && !draft.active() && g.isActive()) {
            refuseWhileUsed(g, "switch off");
        }

        g.setName(draft.name().trim());
        g.setDescription(draft.description() == null || draft.description().isBlank() ? null : draft.description().trim());
        g.setActive(draft.active());
        g.setUpdatedBy(currentUser.getUsername());
        g.setUpdatedAt(clock.instant());

        if (isNew) {
            g.setCreatedBy(currentUser.getUsername());
            g.setCreatedAt(clock.instant());
        }

        RecipientGroupEntity saved = groups.saveAndFlush(g);
        replaceMembers(saved.getId(), draft.members());
        audit.logEvent(null, "RECIPIENT_GROUP_CHANGED", "Recipient group \"" + saved.getName() + "\" " + (isNew ? "created" : "changed")
                + " (" + RecipientValidation.distinct(draft.members()).size() + " entries)", null, null, currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public RecipientGroupEntity duplicate(Long id) {
        RecipientGroupEntity source = groups.findById(id).orElseThrow(() -> new IllegalArgumentException("That group no longer exists."));
        String name = "Copy of " + source.getName();
        int n = 2;

        while (groups.findByNameIgnoreCase(name).isPresent()) {
            name = "Copy " + n++ + " of " + source.getName();
        }

        RecipientGroupEntity copy = new RecipientGroupEntity();
        copy.setName(name.length() > 100 ? name.substring(0, 100) : name);
        copy.setDescription(source.getDescription());
        copy.setActive(true);
        copy.setCreatedBy(currentUser.getUsername());
        copy.setCreatedAt(clock.instant());
        copy.setUpdatedBy(currentUser.getUsername());
        copy.setUpdatedAt(clock.instant());

        RecipientGroupEntity saved = groups.saveAndFlush(copy);
        replaceMembers(saved.getId(), refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.GROUP, id).stream().map(RecipientRef::of).toList());
        audit.logEvent(null, "RECIPIENT_GROUP_CHANGED", "Recipient group \"" + saved.getName() + "\" created as a copy of \"" + source.getName() + "\"",
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    /**
     * Deletes a group. If rules use it the deletion is refused, unless {@code moveRulesTo} names another group that is switched on:
     * the rules are then moved to it, in the same transaction.
     */
    @Transactional
    @PreAuthorize("@access.canManageAutomation(authentication)")
    public void delete(Long id, Long moveRulesTo) {
        RecipientGroupEntity g = groups.findById(id).orElseThrow(() -> new IllegalArgumentException("That group no longer exists."));
        List<RecipientRefEntity> users = refs.findByKindAndValue(RecipientKind.GROUP, String.valueOf(id));

        if (!users.isEmpty()) {
            if (moveRulesTo == null) {
                throw new AutomationValidationException("These use the group: " + String.join(", ", ownersOf(id))
                        + ". Choose another group for them, or change them first.");
            }

            RecipientGroupEntity target = groups.findById(moveRulesTo).filter(RecipientGroupEntity::isActive).filter(other -> !other.getId().equals(id))
                    .orElseThrow(() -> new AutomationValidationException("Choose another group that is switched on to move them to."));

            for (RecipientRefEntity ref : users) {
                refs.delete(ref);
                boolean already = refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(ref.getOwnerType(), ref.getOwnerId()).stream()
                        .anyMatch(r -> r.getKind() == RecipientKind.GROUP && String.valueOf(target.getId()).equals(r.getValue()));

                if (!already) {
                    refs.save(new RecipientRefEntity(ref.getOwnerType(), ref.getOwnerId(), RecipientKind.GROUP, String.valueOf(target.getId())));
                }
            }

            audit.logEvent(null, "RECIPIENT_GROUP_CHANGED", users.size() + " use(s) of group \"" + g.getName() + "\" moved to \"" + target.getName() + "\"",
                    null, null, currentUser.getUsername(), false);
        }

        refs.deleteOf(Owner.GROUP, id);
        groups.delete(g);
        audit.logEvent(null, "RECIPIENT_GROUP_CHANGED", "Recipient group \"" + g.getName() + "\" deleted", null, null, currentUser.getUsername(), false);
    }

    // ------------------------------------------------------------------ internals

    private void refuseWhileUsed(RecipientGroupEntity g, String what) {
        List<String> owners = ownersOf(g.getId());

        if (!owners.isEmpty()) {
            throw new AutomationValidationException("These use the group, so it cannot be left to " + what + " yet: " + String.join(", ", owners)
                    + ". Move them to another group first.");
        }
    }

    private List<String> ownersOf(Long groupId) {
        List<RecipientRefEntity> using = refs.findByKindAndValue(RecipientKind.GROUP, String.valueOf(groupId));
        List<String> names = new ArrayList<>();

        for (RecipientRefEntity ref : using) {
            if (ref.getOwnerType() == Owner.GROUP) {
                continue; // a group cannot contain a group
            }

            rules.findById(ref.getOwnerId()).ifPresent(r -> names.add("rule \"" + r.getName() + "\""
                    + (ref.getOwnerType() == Owner.ESCALATION ? " (escalation)" : "")));
        }

        return names;
    }

    private void replaceMembers(Long groupId, List<RecipientRef> members) {
        refs.deleteOf(Owner.GROUP, groupId);
        Set<RecipientRef> seen = new LinkedHashSet<>(RecipientValidation.distinct(members));
        seen.forEach(m -> refs.save(new RecipientRefEntity(Owner.GROUP, groupId, m.kind(), m.value() == null ? null : m.value().trim())));
    }
}
