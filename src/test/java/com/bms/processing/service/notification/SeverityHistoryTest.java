package com.bms.processing.service.notification;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.NotificationSeverity;
import com.bms.processing.repository.NotificationRepository;
import com.bms.processing.repository.NotificationRouteRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * 10202026 Notifications written under the old scale (INFO, WARNING, CRITICAL) still load, and are read on the new one without any row being
 * rewritten: WARNING reads as HIGH, CRITICAL stays CRITICAL. New notifications are stored under the new names.
 */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class SeverityHistoryTest {

    @Autowired NotificationRepository notifications;
    @Autowired NotificationRouteRepository routes;
    @Autowired JdbcTemplate jdbc;

    @AfterEach
    void tearDown() {
        jdbc.update("delete from notification");
        jdbc.update("delete from notification_route");
    }

    private Long insertOld(String severity, String key) {
        jdbc.update("insert into notification (category, severity, title, dedupe_key, created_at, state) values ('SLA_EXCEEDED', ?, 'Synthetic', ?, current_timestamp, 'ACTIVE')", severity, key);

        return jdbc.queryForObject("select id from notification where dedupe_key = ?", Long.class, key);
    }

    @Test
    void historyWrittenUnderTheOldScaleLoadsOnTheNewOneAndIsNotRewritten() {
        Long warning = insertOld("WARNING", "old-warning");
        Long critical = insertOld("CRITICAL", "old-critical");
        Long info = insertOld("INFO", "old-info");

        assertEquals(NotificationSeverity.HIGH, notifications.findById(warning).orElseThrow().getSeverity());
        assertEquals(NotificationSeverity.CRITICAL, notifications.findById(critical).orElseThrow().getSeverity());
        assertEquals(NotificationSeverity.INFO, notifications.findById(info).orElseThrow().getSeverity());

        assertEquals("WARNING", jdbc.queryForObject("select severity from notification where id = ?", String.class, warning), "the stored text is left as it was");
    }

    @Test
    void newNotificationsAreStoredUnderTheNewNames() {
        for (NotificationSeverity severity : NotificationSeverity.values()) {
            NotificationEntity n = new NotificationEntity();
            n.setCategory(NotificationCategory.SLA_EXCEEDED);
            n.setSeverity(severity);
            n.setTitle("Synthetic");
            n.setDedupeKey("new-" + severity);
            n.setCreatedAt(Instant.parse("2026-10-20T12:00:00Z"));

            Long id = notifications.saveAndFlush(n).getId();

            assertEquals(severity.name(), jdbc.queryForObject("select severity from notification where id = ?", String.class, id));
        }
    }

    @Test
    void aRouteThatSaidWarningMeansHighAndASavedRouteWritesHigh() {
        jdbc.update("insert into notification_route (category, target_type, target_value, min_severity, enabled) values ('SLA_EXCEEDED', 'ROLE', 'ADMIN', 'WARNING', true)");

        NotificationRouteEntity route = routes.findAll().get(0);

        assertEquals(NotificationSeverity.HIGH, route.getMinSeverity());

        route.setSiteName("North Clinic"); // any edit: the whole row is written back
        routes.saveAndFlush(route);

        assertEquals("HIGH", jdbc.queryForObject("select min_severity from notification_route", String.class));
    }
}
