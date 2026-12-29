package com.bms.processing.service;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;

/**
 * Records every change of a case's workflow status, and of each vendor status, with the time and the signed-in user.
 *
 * It listens at the persistence layer instead of at each place that sets a status, so no current or future code path
 * (a service method, a correction, an administrator override, a new feature) can move a case without leaving a record.
 * Turnaround and SLA figures depend on that completeness.
 *
 * The rows are written with plain JDBC just before the transaction completes, on the same connection: they commit or
 * roll back together with the change itself, and the persistence context is not touched while it is flushing. If writing
 * a row fails the failure is logged by type and the case change still goes through: workflow work must not stop because
 * a statistics table is unavailable (the gap then shows up as unknown, never as an invented value).
 */
@Component
public class CaseStatusEventListener implements PostInsertEventListener, PostUpdateEventListener {

    private static final Logger log = LoggerFactory.getLogger(CaseStatusEventListener.class);

    private static final String CASE_STATUS = "patientStatus";
    private static final List<String> VENDORS = List.of("imekaStatus", "duramapStatus", "neuroreaderStatus");

    private final EntityManagerFactory entityManagerFactory;
    private final Clock clock;
    private final ApplicationEventPublisher events;

    public CaseStatusEventListener(EntityManagerFactory entityManagerFactory, Clock clock, ApplicationEventPublisher events) {
        this.entityManagerFactory = entityManagerFactory;
        this.clock = clock;
        this.events = events;
    }

    @PostConstruct
    void register() {
        SessionFactoryImplementor sessionFactory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        EventListenerRegistry registry = sessionFactory.getServiceRegistry().getService(EventListenerRegistry.class);

        registry.appendListeners(EventType.POST_INSERT, this);
        registry.appendListeners(EventType.POST_UPDATE, this);
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        if (!(event.getEntity() instanceof CaseRecordEntity record)) {
            return;
        }

        String[] names = event.getPersister().getPropertyNames();
        Object[] state = event.getState();

        Object status = valueOf(names, state, CASE_STATUS);

        if (status != null) {
            enqueue(event, "case_status_event", record.getId(), null, status, null);
        }

        for (String vendor : VENDORS) {
            Object value = valueOf(names, state, vendor);

            if (value != null) {
                enqueue(event, "vendor_status_event", record.getId(), null, value, vendor);
            }
        }
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        if (!(event.getEntity() instanceof CaseRecordEntity record)) {
            return;
        }

        String[] names = event.getPersister().getPropertyNames();
        Object[] before = event.getOldState();
        Object[] after = event.getState();

        if (before == null) {
            return; // an update without a known previous state cannot be reported as a transition
        }

        Object oldStatus = valueOf(names, before, CASE_STATUS);
        Object newStatus = valueOf(names, after, CASE_STATUS);

        if (newStatus != null && !newStatus.equals(oldStatus)) {
            enqueue(event, "case_status_event", record.getId(), oldStatus, newStatus, null);
        }

        for (String vendor : VENDORS) {
            Object oldValue = valueOf(names, before, vendor);
            Object newValue = valueOf(names, after, vendor);

            if (newValue != null ? !newValue.equals(oldValue) : oldValue != null) {
                enqueue(event, "vendor_status_event", record.getId(), oldValue, newValue, vendor);
            }
        }
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return false;
    }

    // ------------------------------------------------------------------ writing

    private void enqueue(Object event, String table, Long caseId, Object from, Object to, String vendorProperty) {
        org.hibernate.event.spi.AbstractEvent abstractEvent = (org.hibernate.event.spi.AbstractEvent) event;
        Instant at = clock.instant();
        String actor = AuditEventService.resolveActor("SYSTEM");

        abstractEvent.getSession().getActionQueue().registerProcess(session -> {
            try {
                session.doWork(connection -> {
                    boolean vendor = vendorProperty != null;
                    String sql = vendor
                            ? "insert into vendor_status_event (case_record_id, vendor, from_status, to_status, occurred_at, actor) values (?, ?, ?, ?, ?, ?)"
                            : "insert into case_status_event (case_record_id, from_status, to_status, occurred_at, actor) values (?, ?, ?, ?, ?)";

                    // A failing statement aborts a PostgreSQL transaction; the savepoint keeps the case change alive.
                    java.sql.Savepoint savepoint = connection.setSavepoint();

                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        int i = 1;
                        statement.setLong(i++, caseId);

                        if (vendor) {
                            statement.setString(i++, vendorProperty.replace("Status", "").toUpperCase());
                        }

                        statement.setString(i++, from == null ? null : from.toString());
                        statement.setString(i++, to == null ? null : to.toString());
                        statement.setObject(i++, OffsetDateTime.ofInstant(at, ZoneOffset.UTC));
                        statement.setString(i, actor == null || actor.isBlank() ? "SYSTEM" : actor);
                        statement.executeUpdate();

                        if (vendor) {
                            events.publishEvent(new VendorStatusChangedEvent(caseId, vendorProperty.replace("Status", "").toUpperCase(),
                                    from == null ? null : from.toString(), to == null ? null : to.toString(), at));
                        } else if (from instanceof PatientStatus before && to instanceof PatientStatus after) {
                            // 10162026 case ownership follows the status (team) and the person who moved it (operator)
                            events.publishEvent(new DomainEvents.CaseStatusChanged(caseId, before, after, at));
                        } else if (from == null && to instanceof PatientStatus created && "case_status_event".equals(table)) {
                            // 10182026 a new case: automation rules can react to its creation
                            events.publishEvent(new DomainEvents.CaseCreated(caseId, created, at));
                        }
                    } catch (java.sql.SQLException ex) {
                        connection.rollback(savepoint);
                        log.warn("Could not record a workflow history row ({}): {}", table, ex.getClass().getSimpleName());
                    } finally {
                        try {
                            connection.releaseSavepoint(savepoint);
                        } catch (java.sql.SQLException ignored) {
                            // already released by the rollback on some drivers
                        }
                    }
                });
            } catch (RuntimeException ex) {
                log.warn("Could not record a workflow history row ({}): {}", table, ex.getClass().getSimpleName());
            }
        });
    }

    private static Object valueOf(String[] names, Object[] state, String name) {
        int index = Arrays.asList(names).indexOf(name);

        return index < 0 || state == null ? null : state[index];
    }
}
