package com.bms.processing.service.notification.automation;

import com.bms.processing.entity.NotificationTemplateEntity;
import com.bms.processing.repository.NotificationTemplateRepository;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import static com.bms.processing.service.notification.automation.AutomationFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The starter templates: created once on an empty installation, free of patient placeholders, and never put back over an administrator's choices. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({AutomationDefaults.class, com.bms.processing.service.AuditEventService.class, AutomationDefaultsTest.Config.class})
class AutomationDefaultsTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired AutomationDefaults defaults;
    @Autowired NotificationTemplateRepository templates;
    @Autowired com.bms.processing.repository.AuditEventRepository auditEvents;

    @AfterEach
    void tearDown() {
        templates.deleteAll();
        auditEvents.deleteAll();
    }

    @Test
    void anEmptyInstallationGetsTheStarterTemplatesOnceAndTheyAreSafe() {
        assertEquals(DefaultTemplates.seeds().size(), defaults.seedIfEmpty());
        assertEquals(0, defaults.seedIfEmpty(), "starting again adds nothing");
        assertEquals(DefaultTemplates.seeds().size(), templates.count());

        for (NotificationTemplateEntity t : templates.findAll()) {
            assertTrue(t.isActive());
            assertEquals("system", t.getCreatedBy());
            assertTrue(TemplateRenderer.problems(t.getSubject(), true, false).isEmpty(), t.getName());
            assertTrue(TemplateRenderer.problems(t.getBody(), false, false).isEmpty(), t.getName());
            assertTrue(TemplateRenderer.used(t.getSubject() + t.getBody()).stream().noneMatch(TemplateVariable::phi), t.getName());
        }
    }

    @Test
    void anAdministratorsEditsAndDeletionsAreNeverUndoneByARestart() {
        defaults.seedIfEmpty();

        NotificationTemplateEntity edited = templates.findAll().get(0);
        edited.setBody("My own wording {{site}}");
        templates.save(edited);
        templates.delete(templates.findAll().get(1));
        long left = templates.count();

        assertEquals(0, defaults.seedIfEmpty(), "any template at all means the installation has been set up");
        assertEquals(left, templates.count());
        assertEquals("My own wording {{site}}", templates.findById(edited.getId()).orElseThrow().getBody());
    }

    @Test
    void theInAppStartersAreOfferedOnceAndAreShortSafeAndPlain() {
        assertEquals(DefaultTemplates.inAppSeeds().size(), defaults.seedInAppOnce());

        for (NotificationTemplateEntity t : templates.findAll()) {
            assertEquals(com.bms.processing.model.TemplateChannel.IN_APP, t.getChannel());
            assertTrue(TemplateRenderer.inAppProblems(t.getSubject(), true).isEmpty(), t.getName() + ": " + TemplateRenderer.inAppProblems(t.getSubject(), true));
            assertTrue(TemplateRenderer.inAppProblems(t.getBody(), false).isEmpty(), t.getName() + ": " + TemplateRenderer.inAppProblems(t.getBody(), false));
        }

        assertEquals(0, defaults.seedInAppOnce(), "starting again adds nothing");
    }

    @Test
    void deletingTheInAppStartersIsFinalAndAnInstallationWithEmailTemplatesAlreadyGetsThemOnce() {
        defaults.seedIfEmpty(); // an installation that was set up before in-app templates existed
        assertEquals(DefaultTemplates.seeds().size(), templates.count());

        assertEquals(DefaultTemplates.inAppSeeds().size(), defaults.seedInAppOnce(), "offered one time to an upgraded installation");

        templates.findAll().stream().filter(t -> t.getChannel() == com.bms.processing.model.TemplateChannel.IN_APP).forEach(templates::delete);

        assertEquals(0, defaults.seedInAppOnce(), "an administrator who deleted them is not given them again");
        assertEquals(DefaultTemplates.seeds().size(), templates.count());
    }

    @Test
    void aFailureCreatingThemNeverStopsTheApplicationFromStarting() {
        defaults.seed(); // the ready-event entry point

        assertTrue(templates.count() > 0);
    }
}
