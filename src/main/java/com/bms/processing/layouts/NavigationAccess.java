package com.bms.processing.layouts;

import com.bms.processing.service.CurrentUserService;
import com.bms.processing.views.CompletedView;
import com.bms.processing.views.ErrorsView;
import com.bms.processing.views.NotificationCenterView;
import com.bms.processing.views.ProcessedView;
import com.bms.processing.views.ProcessingView;
import com.bms.processing.views.SummaryView;
import com.bms.processing.views.UpcomingView;
import com.bms.processing.views.analytics.AnalyticsView;
import com.bms.processing.views.manage.IntakeRelayView;
import com.bms.processing.views.manage.ManageAuditLogView;
import com.bms.processing.views.manage.ManageDicomView;
import com.bms.processing.views.manage.ManageDiscoveryView;
import com.bms.processing.views.manage.NotificationCenterAdminView;
import com.bms.processing.views.manage.ManagePatientsView;
import com.bms.processing.views.manage.ManageProtocolsView;
import com.bms.processing.views.manage.ManageSitesView;
import com.bms.processing.views.manage.ManageUsersView;
import com.bms.processing.views.manage.SystemHealthView;
import com.bms.processing.views.work.TasksView;
import com.vaadin.flow.component.Component;
import com.vaadin.flow.component.icon.VaadinIcon;

import java.util.ArrayList;
import java.util.List;

/**
 * What the menu offers each kind of account, in one place that has no Vaadin state so it can be tested for every role
 * combination. The menu only decides what to SHOW: every page and every service enforces its own rule, so hiding an entry
 * never grants or removes access. An account that holds several roles gets everything any of them allows.
 *
 * ADMIN does not imply SYSTEM_ADMIN and the reverse is also true. Reading patient work needs a clinical role (ADMIN, USER,
 * VIEWER) or the BMS/PRISM organization; a system administrator alone sees only the administrative entries.
 */
public final class NavigationAccess {

    public enum Section {
        OPERATIONS("Operations", true),
        MANAGEMENT("Management", false),
        ADMINISTRATION("Administration", false);

        private final String label;
        private final boolean expandedByDefault;

        Section(String label, boolean expandedByDefault) {
            this.label = label;
            this.expandedByDefault = expandedByDefault;
        }

        public String label() {
            return label;
        }

        public boolean expandedByDefault() {
            return expandedByDefault;
        }
    }

    /** One menu entry. {@code path} is the registered route of {@code view}; it is filled in by the layout. */
    public record Entry(Section section, String label, Class<? extends Component> view, VaadinIcon icon) {
    }

    /** The roles of the signed-in account, as plain values. */
    public record Principals(boolean admin, boolean user, boolean viewer, boolean bms, boolean prism, boolean systemAdmin) {

        public static Principals of(CurrentUserService current) {
            return new Principals(current.isAdmin(), current.isUser(), current.isViewer(), current.isBms(), current.isPrism(),
                    current.isSystemAdmin());
        }

        /** Patient work: the same people AccessPolicy.canRead admits. */
        public boolean canReadCases() {
            return admin || user || viewer || bms || prism;
        }

        /** Operational, non-patient state such as notifications: patient readers or a system administrator. */
        public boolean canReadOperations() {
            return canReadCases() || systemAdmin;
        }

        /** The notification recipient manager and DICOM configuration: an ADMIN in the PRISM organization, or a system administrator. */
        public boolean isPrismAdminOrSystemAdmin() {
            return (admin && prism) || systemAdmin;
        }

        public boolean canUseAdminNotifications() {
            return isPrismAdminOrSystemAdmin();
        }

        public boolean canUseUsers() {
            return admin || systemAdmin;
        }

        public boolean canUseAnalytics() {
            return admin;
        }

        public boolean canUseProtocolRules() {
            return admin || systemAdmin;
        }

        public boolean canUseAuditLog() {
            return isPrismAdminOrSystemAdmin();
        }

        /** The audit log with events that belong to patients: an ADMIN in PRISM. A system administrator sees the rest. */
        public boolean canSeePatientAudit() {
            return admin && prism;
        }

        public boolean canUseSystemHealth() {
            return systemAdmin;
        }

        public boolean canUseDicomConfiguration() {
            return isPrismAdminOrSystemAdmin();
        }

        public boolean canUseStudyDiscovery() {
            return systemAdmin;
        }

        /** 10202026 The BMS_CACHE study-arrival relay: its health, switch and settings. */
        public boolean canUseIntakeRelay() {
            return systemAdmin;
        }
    }

    private NavigationAccess() {
    }

    /** The entries this account may see with every switchable feature off (the default). */
    public static List<Entry> entriesFor(Principals who) {
        return entriesFor(who, false);
    }

    /**
     * The entries this account may see, grouped by section order and in menu order. Sections with no entries are absent.
     * 10182026: {@code protocolRulesEnabled} is the feature switch; while it is off the entry is offered to nobody, ADMIN included.
     */
    public static List<Entry> entriesFor(Principals who, boolean protocolRulesEnabled) {
        List<Entry> entries = new ArrayList<>();

        if (who.canReadCases()) {
            entries.add(new Entry(Section.OPERATIONS, "Summary", SummaryView.class, VaadinIcon.DASHBOARD));
            entries.add(new Entry(Section.OPERATIONS, "Upcoming", UpcomingView.class, VaadinIcon.CALENDAR));
            entries.add(new Entry(Section.OPERATIONS, "Processing", ProcessingView.class, VaadinIcon.COG));
            entries.add(new Entry(Section.OPERATIONS, "Processed", ProcessedView.class, VaadinIcon.CHECK_CIRCLE_O));
            entries.add(new Entry(Section.OPERATIONS, "Completed", CompletedView.class, VaadinIcon.CHECK_CIRCLE));
            entries.add(new Entry(Section.OPERATIONS, "Errors", ErrorsView.class, VaadinIcon.WARNING));
        }

        if (who.canReadOperations()) {
            entries.add(new Entry(Section.MANAGEMENT, "Notifications", NotificationCenterView.class, VaadinIcon.BELL));
        }

        if (who.canReadCases()) {
            entries.add(new Entry(Section.MANAGEMENT, "Tasks", TasksView.class, VaadinIcon.TASKS));
            entries.add(new Entry(Section.MANAGEMENT, "Patients", ManagePatientsView.class, VaadinIcon.USER_HEART));
            entries.add(new Entry(Section.MANAGEMENT, "Sites", ManageSitesView.class, VaadinIcon.BUILDING));
        }

        if (who.canUseAdminNotifications()) {
            entries.add(new Entry(Section.ADMINISTRATION, "Alerts", NotificationCenterAdminView.class, VaadinIcon.ENVELOPES));
        }

        if (who.canUseUsers()) {
            entries.add(new Entry(Section.ADMINISTRATION, "Users", ManageUsersView.class, VaadinIcon.USERS));
        }

        if (who.canUseAnalytics()) {
            entries.add(new Entry(Section.ADMINISTRATION, "Analytics", AnalyticsView.class, VaadinIcon.CHART));
        }

        if (protocolRulesEnabled && who.canUseProtocolRules()) {
            entries.add(new Entry(Section.ADMINISTRATION, "Protocol Rules", ManageProtocolsView.class, VaadinIcon.CLIPBOARD_CHECK));
        }

        if (who.canUseAuditLog()) {
            entries.add(new Entry(Section.ADMINISTRATION, "Audit Log", ManageAuditLogView.class, VaadinIcon.RECORDS));
        }

        // infrastructure pages follow the listed items, so they stay reachable instead of being orphaned
        if (who.canUseSystemHealth()) {
            entries.add(new Entry(Section.ADMINISTRATION, "System Health", SystemHealthView.class, VaadinIcon.HEART));
        }

        if (who.canUseDicomConfiguration()) {
            entries.add(new Entry(Section.ADMINISTRATION, "DICOM Configuration", ManageDicomView.class, VaadinIcon.SERVER));
        }

        if (who.canUseStudyDiscovery()) {
            entries.add(new Entry(Section.ADMINISTRATION, "Study Discovery", ManageDiscoveryView.class, VaadinIcon.SEARCH));
        }

        if (who.canUseIntakeRelay()) {
            entries.add(new Entry(Section.ADMINISTRATION, "Intake Relay", IntakeRelayView.class, VaadinIcon.EXCHANGE));
        }

        return entries;
    }
}
