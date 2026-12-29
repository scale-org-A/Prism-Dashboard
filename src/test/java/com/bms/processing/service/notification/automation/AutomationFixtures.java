package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationRuleEntity;
import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.entity.RecipientGroupEntity;
import com.bms.processing.entity.RecipientRefEntity;
import com.bms.processing.entity.RecipientRefEntity.Owner;
import com.bms.processing.repository.AppUserRepository;
import com.bms.processing.repository.NotificationRuleRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.repository.RecipientGroupRepository;
import com.bms.processing.repository.RecipientRefRepository;

import java.time.Instant;
import java.util.List;

/** Synthetic users, templates, groups and rules for the automation tests. Nothing here is real. */
final class AutomationFixtures {

    static final Instant T0 = Instant.parse("2026-10-18T14:00:00Z");

    private AutomationFixtures() {
    }

    static AppUserEntity user(AppUserRepository users, String subject, String roles, String groups, String email) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(subject);
        u.setUsername(subject);
        u.setDisplayName(subject.substring(0, 1).toUpperCase() + subject.substring(1) + " Example");
        u.setEmail(email);
        u.setRoleNames(roles);
        u.setGroupNames(groups);
        u.setFirstSeenAt(T0);
        u.setLastLoginAt(T0);

        return users.save(u);
    }

    static NotificationTemplateEntity template(NotificationTemplateRepository templates, String name, String subject, String body, boolean active) {
        NotificationTemplateEntity t = new NotificationTemplateEntity();
        t.setName(name);
        t.setSubject(subject);
        t.setBody(body);
        t.setActive(active);
        t.setCreatedAt(T0);
        t.setUpdatedAt(T0);

        return templates.save(t);
    }

    static NotificationTemplateEntity generic(NotificationTemplateRepository templates) {
        return template(templates, "Generic", "Prism: {{event}}", "{{event}} at {{site}}. Status: {{caseStatus}}. Operator: {{operator}}. Type: {{orderType}}. Due: {{deadline}}. Open {{link}}", true);
    }

    static RecipientGroupEntity group(RecipientGroupRepository groups, RecipientRefRepository refs, String name, boolean active, RecipientRef... members) {
        RecipientGroupEntity g = new RecipientGroupEntity();
        g.setName(name);
        g.setActive(active);
        g.setCreatedAt(T0);
        g.setUpdatedAt(T0);
        g = groups.save(g);

        for (RecipientRef m : members) {
            refs.save(new RecipientRefEntity(Owner.GROUP, g.getId(), m.kind(), m.value()));
        }

        return g;
    }

    /** An enabled in-app rule; the caller adjusts it and saves again. */
    static NotificationRuleEntity rule(NotificationRuleRepository rules, RecipientRefRepository refs, String name, NotificationTrigger trigger,
                                       RecipientRef... recipients) {
        NotificationRuleEntity r = new NotificationRuleEntity();
        r.setName(name);
        r.setTrigger(trigger);
        r.setEnabled(true);
        r.setDeliverInApp(true);
        r.setCreatedAt(T0);
        r.setUpdatedAt(T0);
        r = rules.save(r);

        for (RecipientRef ref : recipients) {
            refs.save(new RecipientRefEntity(Owner.RULE, r.getId(), ref.kind(), ref.value()));
        }

        return r;
    }

    static List<RecipientRef> refs(RecipientRef... refs) {
        return List.of(refs);
    }
}
