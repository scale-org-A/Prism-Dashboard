package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.RecipientGroupEntity;
import com.bms.processing.entity.RecipientRefEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.entity.SiteContactEntity;
import com.bms.processing.model.OwningTeam;
import com.bms.processing.repository.RecipientGroupRepository;
import com.bms.processing.repository.RecipientRefRepository;
import com.bms.processing.repository.SiteContactRepository;
import com.bms.processing.repository.SiteRepository;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Works out who a rule's recipients are, at the moment the event happens. Internal component (the callers are the rule engine and
 * the secured preview service).
 *
 * Every person appears once however many entries name them, so nobody is told twice because they are in two groups. Only active
 * people who may see patient work receive a patient-related notification: a system administrator who reads no cases, a disabled
 * account, or a person the directory does not know is never addressed. Nothing is skipped silently: each entry that could not
 * be turned into a reachable person adds a plain-words problem, which the rule history counts and the editor shows.
 */
@Component
public class RuleRecipientResolver {

    private static final Pattern ADDRESS = Pattern.compile("^[^@\\s,;<>]+@[^@\\s,;<>]+\\.[^@\\s,;<>]+$");

    /** The facts about the case the dynamic kinds read. {@code team} is the organization responsible right now, if any. */
    public record Context(Long caseId, String siteName, OwningTeam team, String operatorUserId) {
        public static final Context NONE = new Context(null, null, null, null);
    }

    /**
     * @param subjects       Keycloak subjects of the people to tell
     * @param externalEmails addresses of people outside Prism (lower case; never the address of someone already in subjects)
     * @param problems       entries that could not be resolved, in words
     */
    public record Resolved(Set<String> subjects, Set<String> externalEmails, List<String> problems) {
    }

    private final RecipientGroupRepository groups;
    private final RecipientRefRepository refs;
    private final SiteRepository sites;
    private final SiteContactRepository siteContacts;

    public RuleRecipientResolver(RecipientGroupRepository groups, RecipientRefRepository refs, SiteRepository sites,
                                 SiteContactRepository siteContacts) {
        this.groups = groups;
        this.refs = refs;
        this.sites = sites;
        this.siteContacts = siteContacts;
    }

    /** True for someone who may see patient work, which is what a case notification reveals. Mirrors AccessPolicy.canRead. */
    public static boolean readsPatientWork(AppUserEntity user) {
        return user.hasRole("ADMIN") || user.hasRole("USER") || user.hasRole("VIEWER") || user.inGroup("BMS") || user.inGroup("PRISM");
    }

    public static boolean validAddress(String address) {
        return address != null && address.length() <= 320 && ADDRESS.matcher(address.trim()).matches();
    }

    public Resolved resolve(Collection<RecipientRef> entries, Context context, List<AppUserEntity> users) {
        Set<String> subjects = new LinkedHashSet<>();
        Set<String> external = new LinkedHashSet<>();
        List<String> problems = new ArrayList<>();

        for (RecipientRef ref : expand(entries, problems)) {
            resolveOne(ref, context, users, subjects, external, problems);
        }

        // someone who is also a Prism user is reached as that user, once
        users.stream().filter(u -> subjects.contains(u.getSubject()) && u.getEmail() != null)
                .forEach(u -> external.remove(u.getEmail().trim().toLowerCase(Locale.ROOT)));

        return new Resolved(subjects, external, List.copyOf(problems));
    }

    /** A saved group stands for its members (one level: a group cannot contain another group). */
    private List<RecipientRef> expand(Collection<RecipientRef> entries, List<String> problems) {
        List<RecipientRef> flat = new ArrayList<>();

        for (RecipientRef ref : entries) {
            if (ref.kind() != RecipientKind.GROUP) {
                flat.add(ref);
                continue;
            }

            Optional<RecipientGroupEntity> group = groupOf(ref.value());

            if (group.isEmpty()) {
                problems.add("A saved recipient group no longer exists.");
            } else if (!group.get().isActive()) {
                problems.add("The recipient group \"" + group.get().getName() + "\" is switched off.");
            } else {
                List<RecipientRefEntity> members = refs.findByOwnerTypeAndOwnerIdOrderByIdAsc(Owner.GROUP, group.get().getId());

                if (members.isEmpty()) {
                    problems.add("The recipient group \"" + group.get().getName() + "\" has no members.");
                }

                members.stream().filter(m -> m.getKind() != RecipientKind.GROUP).map(RecipientRef::of).forEach(flat::add);
            }
        }

        return flat;
    }

    private Optional<RecipientGroupEntity> groupOf(String id) {
        try {
            return groups.findById(Long.valueOf(id));
        } catch (NumberFormatException ex) {
            return Optional.empty();
        }
    }

    private void resolveOne(RecipientRef ref, Context context, List<AppUserEntity> users, Set<String> subjects, Set<String> external,
                            List<String> problems) {
        String value = ref.value() == null ? "" : ref.value().trim();

        switch (ref.kind()) {
            case USER -> {
                Optional<AppUserEntity> user = users.stream().filter(u -> u.getSubject().equals(value)).findFirst();

                if (user.isEmpty() || !user.get().isActive()) {
                    problems.add("A person named in this rule is not an active user.");
                } else if (!readsPatientWork(user.get())) {
                    problems.add(user.get().label() + " cannot see patient work, so is not told about cases.");
                } else {
                    subjects.add(user.get().getSubject());
                }
            }
            case ROLE -> addAll(users.stream().filter(u -> u.hasRole(value.toUpperCase(Locale.ROOT))).toList(),
                    "No active person with the role " + value.toUpperCase(Locale.ROOT) + " can see patient work.", subjects, problems);
            case KEYCLOAK_GROUP -> addAll(users.stream().filter(u -> u.inGroup(value.toUpperCase(Locale.ROOT))).toList(),
                    "No active person in the group " + value.toUpperCase(Locale.ROOT) + " can see patient work.", subjects, problems);
            case RESPONSIBLE_ORGANIZATION -> {
                if (context.team() == null) {
                    problems.add("No organization is responsible for this case right now.");
                } else {
                    addAll(users.stream().filter(u -> u.inGroup(context.team().groupName())).toList(),
                            "No active person belongs to " + context.team().label() + ".", subjects, problems);
                }
            }
            case CASE_OPERATOR -> {
                Optional<AppUserEntity> operator = context.operatorUserId() == null ? Optional.empty()
                        : users.stream().filter(u -> u.getSubject().equals(context.operatorUserId())).findFirst();

                if (operator.isPresent() && operator.get().isActive() && readsPatientWork(operator.get())) {
                    subjects.add(operator.get().getSubject());
                } else {
                    problems.add("No operator is assigned to this case.");
                }
            }
            case SITE_CONTACTS -> {
                List<String> emails = siteContactEmails(context.siteName());

                if (emails.isEmpty()) {
                    problems.add("The site has no contact with an email address.");
                }

                emails.forEach(e -> external.add(e.toLowerCase(Locale.ROOT)));
            }
            case EXTERNAL_EMAIL -> {
                if (validAddress(value)) {
                    external.add(value.toLowerCase(Locale.ROOT));
                } else {
                    problems.add("An outside email address in this rule is not valid.");
                }
            }
            case GROUP -> problems.add("A recipient group cannot contain another group.");
        }
    }

    private void addAll(List<AppUserEntity> matched, String none, Set<String> subjects, List<String> problems) {
        List<AppUserEntity> reachable = matched.stream().filter(AppUserEntity::isActive).filter(RuleRecipientResolver::readsPatientWork).toList();

        if (reachable.isEmpty()) {
            problems.add(none);
        }

        reachable.forEach(u -> subjects.add(u.getSubject()));
    }

    private List<String> siteContactEmails(String siteName) {
        if (siteName == null || siteName.isBlank()) {
            return List.of();
        }

        return sites.findFirstByFacilityNameIgnoreCase(siteName.trim())
                .map(site -> siteContacts.findBySiteOrderByContactNameAsc(site).stream()
                        .map(SiteContactEntity::getEmail).filter(RuleRecipientResolver::validAddress).map(String::trim).toList())
                .orElse(List.of());
    }
}
