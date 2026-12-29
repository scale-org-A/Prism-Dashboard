package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.model.TemplateChannel;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.service.AuditEventService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.time.Clock;

/**
 * Gives a new installation the starter email templates (see {@link DefaultTemplates}) the first time the application starts with no
 * template at all. After that the templates are the administrators' own: nothing is added back or changed on a later start, so a
 * template they edited or deleted stays as they left it. No rule is created: an administrator decides what is announced and to whom.
 */
@Component
public class AutomationDefaults {

    private static final Logger log = LoggerFactory.getLogger(AutomationDefaults.class);

    /** Written once the in-app starters have been offered, so deleting them is final: they are never added back. */
    static final String IN_APP_SEEDED = "NOTIFICATION_INAPP_STARTERS_SEEDED";

    private final NotificationTemplateRepository templates;
    private final Clock clock;
    private final AuditEventRepository auditEvents;
    private final AuditEventService audit;

    public AutomationDefaults(NotificationTemplateRepository templates, Clock clock, AuditEventRepository auditEvents, AuditEventService audit) {
        this.templates = templates;
        this.clock = clock;
        this.auditEvents = auditEvents;
        this.audit = audit;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void seed() {
        try {
            seedIfEmpty();
            seedInAppOnce();
        } catch (RuntimeException ex) {
            // starter templates are a convenience; the application must start without them
            log.warn("The starter email templates could not be created: {}", ex.getClass().getSimpleName());
        }
    }

    /** @return how many templates were created (zero if any template exists) */
    public int seedIfEmpty() {
        if (templates.count() > 0) {
            return 0;
        }

        int created = 0;

        for (DefaultTemplates.Seed seed : DefaultTemplates.seeds()) {
            NotificationTemplateEntity t = new NotificationTemplateEntity();

            t.setName(seed.name());
            t.setDescription(seed.description());
            t.setSubject(seed.subject());
            t.setBody(seed.body());
            t.setActive(true);
            t.setCreatedBy("system");
            t.setCreatedAt(clock.instant());
            t.setUpdatedBy("system");
            t.setUpdatedAt(clock.instant());
            templates.save(t);
            created++;
        }

        log.info("Created {} starter email templates", created);

        return created;
    }

    /**
     * 10202026 Offers the in-app starter templates one time per installation, including one that was set up before in-app templates existed.
     * The offer is recorded in the audit trail; after that, whatever administrators do with them (edit, switch off, delete) is final.
     *
     * @return how many templates were created
     */
    public int seedInAppOnce() {
        boolean offered = auditEvents.findTop500ByCaseRecordIdIsNullOrderByCreatedAtDesc().stream().anyMatch(e -> IN_APP_SEEDED.equals(e.getEventType()))
                || templates.findAllByOrderByNameAsc().stream().anyMatch(t -> t.getChannel() == TemplateChannel.IN_APP);

        if (offered) {
            return 0;
        }

        int created = 0;

        for (DefaultTemplates.Seed seed : DefaultTemplates.inAppSeeds()) {
            if (templates.findByNameIgnoreCase(seed.name()).isPresent()) {
                continue; // an email template already has that name: the administrators' own wording wins
            }

            NotificationTemplateEntity t = new NotificationTemplateEntity();

            t.setName(seed.name());
            t.setDescription(seed.description());
            t.setSubject(seed.subject());
            t.setBody(seed.body());
            t.setChannel(TemplateChannel.IN_APP);
            t.setActive(true);
            t.setCreatedBy("system");
            t.setCreatedAt(clock.instant());
            t.setUpdatedBy("system");
            t.setUpdatedAt(clock.instant());
            templates.save(t);
            created++;
        }

        audit.logEvent(null, IN_APP_SEEDED, "Starter in-app notification templates were offered (" + created + ")", null, null, "system", false);
        log.info("Created {} starter in-app templates", created);

        return created;
    }
}
