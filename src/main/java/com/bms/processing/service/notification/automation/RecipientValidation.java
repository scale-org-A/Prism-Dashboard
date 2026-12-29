package com.bms.processing.service.notification.automation;

import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.RecipientGroupRepository;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** The checks shared by rules and recipient groups on the recipient entries they list. Pure apart from the lookups it is given. */
final class RecipientValidation {

    private RecipientValidation() {
    }

    /** The entries with their values in the form they are stored (roles and groups upper case, addresses lower case) and each only once. */
    static List<RecipientRef> distinct(List<RecipientRef> entries) {
        Set<RecipientRef> out = new LinkedHashSet<>();

        if (entries == null) {
            return List.of();
        }

        for (RecipientRef ref : entries) {
            if (ref == null || ref.kind() == null) {
                continue;
            }

            String value = ref.value() == null ? null : ref.value().trim();

            if (!ref.kind().needsValue()) {
                value = null;
            } else if (ref.kind() == RecipientKind.ROLE || ref.kind() == RecipientKind.KEYCLOAK_GROUP) {
                value = value == null ? null : value.toUpperCase(Locale.ROOT);
            } else if (ref.kind() == RecipientKind.EXTERNAL_EMAIL) {
                value = value == null ? null : value.toLowerCase(Locale.ROOT);
            }

            out.add(new RecipientRef(ref.kind(), value));
        }

        return new ArrayList<>(out);
    }

    /** What is wrong with the entries, in words. A saved group may only be named where {@code allowGroups}. */
    static List<String> problems(List<RecipientRef> entries, AppUserRepository users, RecipientGroupRepository groups, boolean allowGroups) {
        List<String> problems = new ArrayList<>();

        for (RecipientRef ref : distinct(entries)) {
            String value = ref.value();

            if (ref.kind().needsValue() && (value == null || value.isEmpty())) {
                problems.add(ref.kind().label() + ": choose who.");
                continue;
            }

            switch (ref.kind()) {
                case USER -> {
                    if (users.findBySubject(value).filter(u -> u.isActive()).isEmpty()) {
                        problems.add("A person you chose is not a known, active user.");
                    }
                }
                case ROLE -> {
                    if (!RecipientGroupService.ROLES.contains(value)) {
                        problems.add("The role \"" + value + "\" is not one of Admin, User or Viewer.");
                    }
                }
                case KEYCLOAK_GROUP -> {
                    if (!RecipientGroupService.GROUP_NAME.matcher(value).matches()) {
                        problems.add("The group name \"" + value + "\" is not valid (letters, digits, - _ /).");
                    }
                }
                case EXTERNAL_EMAIL -> {
                    if (!RuleRecipientResolver.validAddress(value)) {
                        problems.add("\"" + value + "\" is not a valid email address.");
                    }
                }
                case GROUP -> {
                    if (!allowGroups) {
                        problems.add("A recipient group cannot contain another group.");
                    } else {
                        try {
                            if (groups.findById(Long.valueOf(value)).filter(g -> g.isActive()).isEmpty()) {
                                problems.add("A recipient group you chose no longer exists or is switched off.");
                            }
                        } catch (NumberFormatException ex) {
                            problems.add("A recipient group you chose is not valid.");
                        }
                    }
                }
                default -> {
                }
            }
        }

        return problems;
    }
}
