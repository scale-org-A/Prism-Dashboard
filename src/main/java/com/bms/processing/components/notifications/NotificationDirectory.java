package com.bms.processing.components.notifications;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.service.UserDirectoryService;
import com.bms.processing.service.notification.automation.NotificationRuleService;
import com.bms.processing.service.notification.automation.NotificationTemplateService;
import com.bms.processing.service.notification.automation.RecipientGroupService;
import com.bms.processing.service.notification.automation.RecipientKind;
import com.bms.processing.service.notification.automation.RecipientRef;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.TreeSet;

/**
 * What the pickers on the Alerts page choose from: the people who have signed in, the organization groups they belong to, the
 * saved recipient groups, the sites and the email templates. Loaded through the secured services, so it only works for people allowed
 * to manage automation; {@link #refresh()} reads it again after a change.
 */
public class NotificationDirectory {

    private final UserDirectoryService people;
    private final RecipientGroupService groupService;
    private final NotificationRuleService ruleService;
    private final NotificationTemplateService templateService;

    private List<AppUserEntity> users = List.of();
    private List<String> keycloakGroups = List.of();
    private List<RecipientGroupService.Row> groups = List.of();
    private List<String> sites = List.of();
    private List<NotificationTemplateService.Row> templates = List.of();

    public NotificationDirectory(UserDirectoryService people, RecipientGroupService groupService, NotificationRuleService ruleService,
                                 NotificationTemplateService templateService) {
        this.people = people;
        this.groupService = groupService;
        this.ruleService = ruleService;
        this.templateService = templateService;
        refresh();
    }

    public final void refresh() {
        users = people.findActive();

        TreeSet<String> names = new TreeSet<>(List.of("PRISM", "BMS"));
        users.forEach(u -> names.addAll(u.groups()));
        keycloakGroups = new ArrayList<>(names);

        groups = groupService.list();
        sites = ruleService.sites();
        templates = templateService.list();
    }

    public List<AppUserEntity> users() {
        return users;
    }

    public List<String> keycloakGroups() {
        return keycloakGroups;
    }

    public List<RecipientGroupService.Row> groups() {
        return groups;
    }

    public List<String> sites() {
        return sites;
    }

    public List<NotificationTemplateService.Row> templates() {
        return templates;
    }

    public String userName(String subject) {
        return users.stream().filter(u -> u.getSubject().equals(subject)).findFirst().map(AppUserEntity::label).orElse("(unknown person)");
    }

    public String groupName(String id) {
        return groups.stream().filter(g -> String.valueOf(g.group().getId()).equals(id)).findFirst().map(g -> g.group().getName()).orElse("(removed group)");
    }

    /** A recipient entry in plain words. */
    public String describe(RecipientRef ref) {
        String value = ref.value() == null ? "" : ref.value();

        return switch (ref.kind()) {
            case USER -> userName(value);
            case ROLE -> "Everyone with the role " + capitalized(value);
            case KEYCLOAK_GROUP -> "Group " + value;
            case RESPONSIBLE_ORGANIZATION -> "Responsible organization";
            case CASE_OPERATOR -> "Case operator";
            case SITE_CONTACTS -> "Site contacts";
            case EXTERNAL_EMAIL -> value;
            case GROUP -> "Saved group: " + groupName(value);
        };
    }

    /** A short line for a list: the first few entries, then how many more. */
    public String summarize(List<RecipientRef> refs, int shown) {
        if (refs.isEmpty()) {
            return "Nobody chosen";
        }

        String head = refs.stream().limit(shown).map(this::describe).reduce((a, b) -> a + ", " + b).orElse("");

        return refs.size() > shown ? head + " and " + (refs.size() - shown) + " more" : head;
    }

    static String capitalized(String value) {
        return value.isEmpty() ? value : value.substring(0, 1).toUpperCase(Locale.ROOT) + value.substring(1).toLowerCase(Locale.ROOT);
    }

    /** Whether the kind can appear in the picker for this use. */
    public static boolean offered(RecipientKind kind, boolean allowGroups) {
        return kind != RecipientKind.GROUP || allowGroups;
    }
}
