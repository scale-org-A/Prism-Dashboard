package com.bms.processing.config;

import com.bms.processing.layouts.NavigationAccess.Principals;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who is sent to System Health instead of a refusal page when opening the start address. */
class SystemAdminLandingTest {

    @Test
    void aSystemAdministratorWhoReadsNoPatientWorkLandsOnSystemHealth() {
        assertTrue(SystemAdminLanding.landsOnHealth(new Principals(false, false, false, false, false, true)));
    }

    @Test
    void anyoneWhoReadsPatientWorkKeepsTheSummary() {
        assertFalse(SystemAdminLanding.landsOnHealth(new Principals(true, false, false, false, false, true)), "admin and system admin");
        assertFalse(SystemAdminLanding.landsOnHealth(new Principals(false, true, false, false, false, true)), "user and system admin");
        assertFalse(SystemAdminLanding.landsOnHealth(new Principals(false, false, true, false, false, false)), "viewer");
        assertFalse(SystemAdminLanding.landsOnHealth(new Principals(false, false, false, true, false, false)), "BMS");
    }

    @Test
    void anAccountWithNoRoleIsNotRedirected() {
        assertFalse(SystemAdminLanding.landsOnHealth(new Principals(false, false, false, false, false, false)));
    }
}
