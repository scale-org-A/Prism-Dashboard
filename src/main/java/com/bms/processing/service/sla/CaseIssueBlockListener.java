package com.bms.processing.service.sla;

import com.bms.processing.entity.CaseIssueEntity;
import com.bms.processing.model.CaseIssueStatus;
import jakarta.annotation.PostConstruct;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.engine.spi.SessionFactoryImplementor;
import org.hibernate.event.service.spi.EventListenerRegistry;
import org.hibernate.event.spi.AbstractEvent;
import org.hibernate.event.spi.EventType;
import org.hibernate.event.spi.PostDeleteEvent;
import org.hibernate.event.spi.PostDeleteEventListener;
import org.hibernate.event.spi.PostInsertEvent;
import org.hibernate.event.spi.PostInsertEventListener;
import org.hibernate.event.spi.PostUpdateEvent;
import org.hibernate.event.spi.PostUpdateEventListener;
import org.hibernate.persister.entity.EntityPersister;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Arrays;

/**
 * Records when a case is blocked: an interval opens when a case issue becomes ACTIVE and BLOCKING and closes when it is
 * resolved, stops blocking or is deleted. The turnaround clock pauses during these intervals.
 *
 * It listens at the persistence layer, like the workflow-status recorder, so no path that changes an issue (the service, a
 * protocol check, a direct save, a bulk delete) can open or close a block without it being recorded. Times come from the
 * application clock, not from the issue's own zoneless timestamps.
 *
 * The rows are plain JDBC written just before the transaction completes, on the same connection: they commit or roll back with
 * the issue change. A failing write is logged by type and the issue change still goes through (the gap then shows up as a
 * derived interval, see {@link BlockedIntervals}, never as an invented one).
 */
@Component
public class CaseIssueBlockListener implements PostInsertEventListener, PostUpdateEventListener, PostDeleteEventListener {

    private static final Logger log = LoggerFactory.getLogger(CaseIssueBlockListener.class);

    private final EntityManagerFactory entityManagerFactory;
    private final Clock clock;

    public CaseIssueBlockListener(EntityManagerFactory entityManagerFactory, Clock clock) {
        this.entityManagerFactory = entityManagerFactory;
        this.clock = clock;
    }

    @PostConstruct
    void register() {
        SessionFactoryImplementor sessionFactory = entityManagerFactory.unwrap(SessionFactoryImplementor.class);
        EventListenerRegistry registry = sessionFactory.getServiceRegistry().getService(EventListenerRegistry.class);

        registry.appendListeners(EventType.POST_INSERT, this);
        registry.appendListeners(EventType.POST_UPDATE, this);
        registry.appendListeners(EventType.POST_DELETE, this);
    }

    /** An issue blocks while it is active and marked blocking. */
    static boolean blocks(Object status, Object blocking) {
        return CaseIssueStatus.ACTIVE.equals(status) && Boolean.TRUE.equals(blocking);
    }

    @Override
    public void onPostInsert(PostInsertEvent event) {
        if (!(event.getEntity() instanceof CaseIssueEntity issue)) {
            return;
        }

        if (blocks(valueOf(event.getPersister().getPropertyNames(), event.getState(), "status"),
                valueOf(event.getPersister().getPropertyNames(), event.getState(), "blocking"))) {
            open(event, caseIdOf(issue), issue.getId());
        }
    }

    @Override
    public void onPostUpdate(PostUpdateEvent event) {
        if (!(event.getEntity() instanceof CaseIssueEntity issue) || event.getOldState() == null) {
            return;
        }

        String[] names = event.getPersister().getPropertyNames();
        boolean before = blocks(valueOf(names, event.getOldState(), "status"), valueOf(names, event.getOldState(), "blocking"));
        boolean after = blocks(valueOf(names, event.getState(), "status"), valueOf(names, event.getState(), "blocking"));

        if (!before && after) {
            open(event, caseIdOf(issue), issue.getId());
        } else if (before && !after) {
            close(event, issue.getId());
        }
    }

    @Override
    public void onPostDelete(PostDeleteEvent event) {
        if (!(event.getEntity() instanceof CaseIssueEntity issue)) {
            return;
        }

        String[] names = event.getPersister().getPropertyNames();

        if (blocks(valueOf(names, event.getDeletedState(), "status"), valueOf(names, event.getDeletedState(), "blocking"))) {
            close(event, issue.getId());
        }
    }

    @Override
    public boolean requiresPostCommitHandling(EntityPersister persister) {
        return false;
    }

    // ------------------------------------------------------------------ writing

    private void open(Object event, Long caseId, Long issueId) {
        if (caseId == null || issueId == null) {
            return;
        }

        write(event, "insert into case_blocked_interval (case_record_id, issue_id, started_at) values (?, ?, ?)", statement -> {
            statement.setLong(1, caseId);
            statement.setLong(2, issueId);
            statement.setObject(3, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        });
    }

    private void close(Object event, Long issueId) {
        if (issueId == null) {
            return;
        }

        write(event, "update case_blocked_interval set ended_at = ? where issue_id = ? and ended_at is null", statement -> {
            statement.setObject(1, OffsetDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
            statement.setLong(2, issueId);
        });
    }

    private interface Binder {
        void bind(PreparedStatement statement) throws java.sql.SQLException;
    }

    private void write(Object event, String sql, Binder binder) {
        AbstractEvent abstractEvent = (AbstractEvent) event;

        abstractEvent.getSession().getActionQueue().registerProcess(session -> {
            try {
                session.doWork(connection -> {
                    // A failing statement aborts a PostgreSQL transaction; the savepoint keeps the issue change alive.
                    java.sql.Savepoint savepoint = connection.setSavepoint();

                    try (PreparedStatement statement = connection.prepareStatement(sql)) {
                        binder.bind(statement);
                        statement.executeUpdate();
                    } catch (java.sql.SQLException ex) {
                        connection.rollback(savepoint);
                        log.warn("Could not record a blocked interval: {}", ex.getClass().getSimpleName());
                    } finally {
                        try {
                            connection.releaseSavepoint(savepoint);
                        } catch (java.sql.SQLException ignored) {
                            // already released by the rollback on some drivers
                        }
                    }
                });
            } catch (RuntimeException ex) {
                log.warn("Could not record a blocked interval: {}", ex.getClass().getSimpleName());
            }
        });
    }

    private static Long caseIdOf(CaseIssueEntity issue) {
        return issue.getCaseRecord() == null ? null : issue.getCaseRecord().getId();
    }

    private static Object valueOf(String[] names, Object[] state, String name) {
        int index = Arrays.asList(names).indexOf(name);

        return index < 0 || state == null ? null : state[index];
    }
}
