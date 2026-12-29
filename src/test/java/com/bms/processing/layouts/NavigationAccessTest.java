package com.bms.processing.layouts;

import com.bms.processing.layouts.NavigationAccess.Entry;
import com.bms.processing.layouts.NavigationAccess.Principals;
import com.bms.processing.layouts.NavigationAccess.Section;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the menu offers each kind of account. The menu only shows; pages and services enforce, and are tested separately. */
class NavigationAccessTest {

    private static final Principals NOBODY = new Principals(false, false, false, false, false, false);

    private static Principals admin() {
        return new Principals(true, false, false, false, false, false);
    }

    private static Principals adminInPrism() {
        return new Principals(true, false, false, false, true, false);
    }

    private static Principals user() {
        return new Principals(false, true, false, false, false, false);
    }

    private static Principals viewer() {
        return new Principals(false, false, true, false, false, false);
    }

    private static Principals bms() {
        return new Principals(false, false, false, true, false, false);
    }

    private static Principals systemAdminOnly() {
        return new Principals(false, false, false, false, false, true);
    }

    private static List<String> labels(Principals who, Section section) {
        return NavigationAccess.entriesFor(who).stream().filter(e -> e.section() == section).map(Entry::label).toList();
    }

    @Test
    void thereAreExactlyThreeSectionsAndOnlyOperationsStartsExpanded() {
        assertEquals(List.of(Section.OPERATIONS, Section.MANAGEMENT, Section.ADMINISTRATION), List.of(Section.values()));
        assertTrue(Section.OPERATIONS.expandedByDefault());
        assertFalse(Section.MANAGEMENT.expandedByDefault());
        assertFalse(Section.ADMINISTRATION.expandedByDefault());
        assertEquals(List.of("Operations", "Management", "Administration"), List.of(Section.values()).stream().map(Section::label).toList());
    }

    @Test
    void operationsListsTheSixCaseStagesInOrder() {
        assertEquals(List.of("Summary", "Upcoming", "Processing", "Processed", "Completed", "Errors"), labels(user(), Section.OPERATIONS));
    }

    @Test
    void managementListsNotificationsTasksPatientsSitesInOrder() {
        assertEquals(List.of("Notifications", "Tasks", "Patients", "Sites"), labels(user(), Section.MANAGEMENT));
    }

    @Test
    void administrationForAnAdminInPrismIsTheListedItemsInOrder() {
        assertEquals(List.of("Alerts", "Users", "Analytics", "Audit Log", "DICOM Configuration"),
                labels(adminInPrism(), Section.ADMINISTRATION));
    }

    @Test
    void administrationForASystemAdministratorEndsWithTheInfrastructurePagesAfterTheListedItems() {
        assertEquals(List.of("Alerts", "Users", "Audit Log", "System Health",
                "DICOM Configuration", "Study Discovery", "Intake Relay"), labels(systemAdminOnly(), Section.ADMINISTRATION));
    }

    @Test
    void protocolRulesIsOfferedToNobodyWhileTheFeatureIsOffAndNoSectionIsLeftEmpty() {
        for (Principals who : List.of(admin(), adminInPrism(), systemAdminOnly(), new Principals(true, true, true, true, true, true))) {
            // the one-argument form and an explicit "off" both leave it out, administrators included
            assertFalse(NavigationAccess.entriesFor(who).stream().anyMatch(e -> e.label().equals("Protocol Rules")));
            assertFalse(NavigationAccess.entriesFor(who, false).stream().anyMatch(e -> e.label().equals("Protocol Rules")));
        }

        // a section with no entries is not drawn: the menu lists only sections that have entries for the account
        assertTrue(NavigationAccess.entriesFor(user()).stream().noneMatch(e -> e.section() == Section.ADMINISTRATION));
        assertTrue(NavigationAccess.entriesFor(NOBODY).isEmpty());
    }

    @Test
    void protocolRulesReturnsForAdminsAndSystemAdministratorsOnlyWhenTheFeatureIsSwitchedOn() {
        for (Principals who : List.of(admin(), adminInPrism(), systemAdminOnly())) {
            List<String> on = NavigationAccess.entriesFor(who, true).stream()
                    .filter(e -> e.section() == Section.ADMINISTRATION).map(Entry::label).toList();

            assertTrue(on.contains("Protocol Rules"), "switched on, " + who);
        }

        for (Principals who : List.of(user(), viewer(), bms(), NOBODY)) {
            assertFalse(NavigationAccess.entriesFor(who, true).stream().anyMatch(e -> e.label().equals("Protocol Rules")),
                    "switching it on grants nothing to " + who);
        }

        // and the position in the menu is the one it always had
        assertEquals(List.of("Alerts", "Users", "Analytics", "Protocol Rules", "Audit Log", "DICOM Configuration"),
                NavigationAccess.entriesFor(adminInPrism(), true).stream().filter(e -> e.section() == Section.ADMINISTRATION)
                        .map(Entry::label).toList());
    }

    @Test
    void theRetiredEntriesAreGone() {
        List<String> all = NavigationAccess.entriesFor(new Principals(true, true, true, true, true, true)).stream().map(Entry::label).toList();

        for (String retired : List.of("Overview", "Incoming Studies", "My Tasks", "Team Tasks", "Overdue Tasks", "SLA Policies",
                "SLA and Turnaround", "Manage", "Notification Center", "My Notifications")) {
            assertFalse(all.contains(retired), retired + " must not be offered");
        }
    }

    @Test
    void alertsAndMyNotificationsAreTwoEntriesForTwoDifferentPeople() {
        // the personal inbox is for everyone who reads operations; the configuration workspace only for the people who manage it
        assertEquals(List.of("Notifications"), labels(user(), Section.MANAGEMENT).subList(0, 1));
        assertFalse(labels(user(), Section.ADMINISTRATION).contains("Alerts"), "an ordinary user has no Alerts workspace");
        assertFalse(labels(admin(), Section.ADMINISTRATION).contains("Alerts"), "an administrator outside PRISM does not manage alerts");
        assertTrue(labels(adminInPrism(), Section.ADMINISTRATION).contains("Alerts"));
        assertTrue(labels(adminInPrism(), Section.MANAGEMENT).contains("Notifications"));
        assertTrue(labels(systemAdminOnly(), Section.ADMINISTRATION).contains("Alerts"));

        var entries = NavigationAccess.entriesFor(adminInPrism());
        var inbox = entries.stream().filter(e -> e.label().equals("Notifications")).findFirst().orElseThrow();
        var alerts = entries.stream().filter(e -> e.label().equals("Alerts")).findFirst().orElseThrow();

        assertNotEquals(inbox.view(), alerts.view(), "the inbox and the workspace are different pages");
    }

    @Test
    void anAdminWithoutThePrismOrganizationDoesNotSeeTheNotificationManagerAuditLogOrDicomConfiguration() {
        List<String> admin = labels(admin(), Section.ADMINISTRATION);

        assertEquals(List.of("Users", "Analytics"), admin);
    }

    @Test
    void analyticsIsForAdministratorsOnlyNotSystemAdministrators() {
        assertTrue(labels(admin(), Section.ADMINISTRATION).contains("Analytics"));
        assertFalse(labels(systemAdminOnly(), Section.ADMINISTRATION).contains("Analytics"));
        assertFalse(labels(user(), Section.ADMINISTRATION).contains("Analytics"));
    }

    @Test
    void notificationRoutingHasNoMenuEntryOfItsOwnAnyMoreAlertsIsTheWorkspace() {
        // 10202026 retired: its routes and escalation rules are administered in Alerts > Delivery, which both kinds of administrator open
        for (Principals who : List.of(systemAdminOnly(), adminInPrism(), new Principals(true, false, false, false, true, true))) {
            List<String> administration = labels(who, Section.ADMINISTRATION);

            assertFalse(administration.contains("Notification Routing"));
            assertTrue(administration.contains("Alerts"));
        }
    }

    @Test
    void adminDoesNotImplySystemAdministratorAndTheOtherWayRound() {
        List<String> admin = labels(adminInPrism(), Section.ADMINISTRATION);
        List<String> sys = labels(systemAdminOnly(), Section.ADMINISTRATION);

        assertFalse(admin.contains("System Health"));
        assertFalse(admin.contains("Study Discovery"));
        assertFalse(sys.contains("Analytics"));
        // and a system administrator alone reads no patient work
        assertTrue(labels(systemAdminOnly(), Section.OPERATIONS).isEmpty());
        assertEquals(List.of("Notifications"), labels(systemAdminOnly(), Section.MANAGEMENT));
    }

    @Test
    void anAccountWithBothRolesGetsTheUnionOfWhatEachAllows() {
        Principals both = new Principals(true, false, false, false, true, true);
        List<String> administration = labels(both, Section.ADMINISTRATION);

        assertTrue(administration.containsAll(List.of("Analytics", "Alerts", "System Health", "Users", "Audit Log")));
        assertEquals(6, labels(both, Section.OPERATIONS).size());
    }

    @Test
    void viewersAndBmsSeeThePatientWorkButNoAdministration() {
        for (Principals who : List.of(viewer(), bms())) {
            assertEquals(6, labels(who, Section.OPERATIONS).size());
            assertEquals(4, labels(who, Section.MANAGEMENT).size());
            assertTrue(labels(who, Section.ADMINISTRATION).isEmpty());
        }
    }

    @Test
    void anAccountWithNoRoleSeesNoMenuAtAll() {
        assertTrue(NavigationAccess.entriesFor(NOBODY).isEmpty());
    }

    @Test
    void theAuditLogSplitGivesPatientEventsOnlyToAnAdminInPrism() {
        assertTrue(adminInPrism().canSeePatientAudit());
        assertFalse(systemAdminOnly().canSeePatientAudit());
        assertTrue(systemAdminOnly().canUseAuditLog());
        assertFalse(admin().canUseAuditLog());
    }

    @Test
    void theActiveSectionIsFoundByPathAndTheRootMatchesOnlyTheRoot() {
        assertTrue(MainLayout.isCurrent("", ""));
        assertFalse(MainLayout.isCurrent("", "upcoming"));
        assertTrue(MainLayout.isCurrent("tasks", "tasks"));
        assertTrue(MainLayout.isCurrent("manage/patients", "manage/patients/42"));
        assertFalse(MainLayout.isCurrent("tasks", "tasksheet"));
        assertTrue(MainLayout.isCurrent("/analytics/", "analytics"));
    }
}
