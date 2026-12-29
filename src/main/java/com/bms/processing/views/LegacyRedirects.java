package com.bms.processing.views;

import com.vaadin.flow.component.html.Div;
import com.vaadin.flow.router.BeforeEnterEvent;
import com.vaadin.flow.router.BeforeEnterObserver;
import com.vaadin.flow.router.QueryParameters;
import com.vaadin.flow.router.Route;
import jakarta.annotation.security.PermitAll;

/**
 * 10162026 Phase 2.1: addresses of pages that were folded into others, so bookmarks, emailed links and notification links keep
 * working. Each one forwards before anything is drawn. They still require a signed-in user; the page they forward to decides
 * who may actually see it.
 */
public final class LegacyRedirects {

    private LegacyRedirects() {
    }

    /** Where an old address now lives, for tests and for documentation. */
    public static final java.util.Map<String, String> TARGETS = java.util.Map.of(
            "overview", "",
            "operations", "",
            "tasks/mine", "tasks?scope=mine",
            "tasks/team", "tasks?scope=team",
            "tasks/overdue", "tasks?scope=overdue",
            "analytics/sla", "analytics",
            "incoming-studies", "upcoming",
            // 10192026 the administration page formerly called Notification Center is Alerts
            "manage/notifications", "manage/alerts",
            // 10202026 the earlier email setup page and the Notification Routing page were folded into Alerts > Delivery
            "manage/notifications/legacy", "manage/alerts",
            "manage/notification-routing", "manage/alerts"
    );

    abstract static class Redirect extends Div implements BeforeEnterObserver {
        private final String target;

        Redirect(String target) {
            this.target = target;
        }

        @Override
        public void beforeEnter(BeforeEnterEvent event) {
            int query = target.indexOf('?');

            if (query < 0) {
                event.forwardTo(target);
            } else {
                event.forwardTo(target.substring(0, query), QueryParameters.fromString(target.substring(query + 1)));
            }
        }
    }

    @PermitAll
    @Route("overview")
    public static class Overview extends Redirect {
        public Overview() {
            super(TARGETS.get("overview"));
        }
    }

    @PermitAll
    @Route("operations")
    public static class Operations extends Redirect {
        public Operations() {
            super(TARGETS.get("operations"));
        }
    }

    @PermitAll
    @Route("tasks/mine")
    public static class MyTasks extends Redirect {
        public MyTasks() {
            super(TARGETS.get("tasks/mine"));
        }
    }

    @PermitAll
    @Route("tasks/team")
    public static class TeamTasks extends Redirect {
        public TeamTasks() {
            super(TARGETS.get("tasks/team"));
        }
    }

    @PermitAll
    @Route("tasks/overdue")
    public static class OverdueTasks extends Redirect {
        public OverdueTasks() {
            super(TARGETS.get("tasks/overdue"));
        }
    }

    @PermitAll
    @Route("analytics/sla")
    public static class SlaDashboard extends Redirect {
        public SlaDashboard() {
            super(TARGETS.get("analytics/sla"));
        }
    }

    @PermitAll
    @Route("manage/notifications")
    public static class AlertsAdministration extends Redirect {
        public AlertsAdministration() {
            super(TARGETS.get("manage/notifications"));
        }
    }

    @PermitAll
    @Route("manage/notifications/legacy")
    public static class EarlierEmailSetup extends Redirect {
        public EarlierEmailSetup() {
            super(TARGETS.get("manage/notifications/legacy"));
        }
    }

    @PermitAll
    @Route("manage/notification-routing")
    public static class NotificationRouting extends Redirect {
        public NotificationRouting() {
            super(TARGETS.get("manage/notification-routing"));
        }
    }

    @PermitAll
    @Route("incoming-studies")
    public static class IncomingStudies extends Redirect {
        public IncomingStudies() {
            super(TARGETS.get("incoming-studies"));
        }
    }
}
