package com.bms.processing.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The rules behind the Administration pages (Phase 2.1). ADMIN and SYSTEM_ADMIN are separate; holding both combines them. */
class AdministrationPolicyTest {

    private final AccessPolicy enforced = new AccessPolicy(true);
    private final AccessPolicy lever = new AccessPolicy(false);

    private static Authentication as(String... authorities) {
        return new TestingAuthenticationToken("someone", "n/a", authorities);
    }

    // ------------------------------------------------------------ users

    @Test
    void accountAdministrationIsForAdminsAndSystemAdminsOnly() {
        assertTrue(enforced.canManageUsers(as("ROLE_ADMIN")));
        assertTrue(enforced.canManageUsers(as("ROLE_SYSTEM_ADMIN")));
        assertTrue(enforced.canManageUsers(as("ROLE_ADMIN", "ROLE_SYSTEM_ADMIN")));
        assertFalse(enforced.canManageUsers(as("ROLE_USER")));
        assertFalse(enforced.canManageUsers(as("ROLE_VIEWER", "GROUP_PRISM", "GROUP_BMS")));
        assertFalse(enforced.canManageUsers(as()));
    }

    @Test
    void theEmergencyLeverNeverOpensAccountAdministration() {
        assertFalse(lever.canManageUsers(as("ROLE_NOBODY")), "accounts are never opened to roleless callers");
    }

    @Test
    void settingSomeoneElsesTemporaryPasswordIsForSystemAdministratorsOnly() {
        assertTrue(enforced.canSetPasswords(as("ROLE_SYSTEM_ADMIN")));
        assertTrue(enforced.canSetPasswords(as("ROLE_ADMIN", "ROLE_SYSTEM_ADMIN")));
        assertFalse(enforced.canSetPasswords(as("ROLE_ADMIN")), "managing users is not managing credentials");
        assertFalse(enforced.canSetPasswords(as("ROLE_ADMIN", "GROUP_PRISM")));
        assertFalse(enforced.canSetPasswords(as("ROLE_USER", "GROUP_PRISM", "GROUP_BMS")));
        assertFalse(enforced.canSetPasswords(as("ROLE_VIEWER")));
        assertFalse(enforced.canSetPasswords(as()));
        assertFalse(enforced.canSetPasswords(new AnonymousAuthenticationToken("k", "anon", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"))));
    }

    @Test
    void theEmergencyLeverNeverOpensPasswordSetting() {
        assertFalse(lever.canSetPasswords(as("ROLE_ADMIN")));
        assertFalse(lever.canSetPasswords(as("ROLE_NOBODY")));
        assertTrue(lever.canSetPasswords(as("ROLE_SYSTEM_ADMIN")), "like the other SYSTEM_ADMIN rules it does not depend on the lever");
    }

    // ------------------------------------------------------------ audit

    @Test
    void administrativeAuditIsReadableByAdminsAndSystemAdminsButPatientAuditOnlyByAdmins() {
        assertTrue(enforced.canReadAdministrativeAudit(as("ROLE_SYSTEM_ADMIN")));
        assertTrue(enforced.canReadAdministrativeAudit(as("ROLE_ADMIN")));
        assertFalse(enforced.canReadAdministrativeAudit(as("ROLE_USER")));
        assertFalse(enforced.canReadAdministrativeAudit(as("ROLE_VIEWER")));

        assertFalse(enforced.isAdmin(as("ROLE_SYSTEM_ADMIN")), "a system administrator still cannot read patient audit");
    }

    // ------------------------------------------------------------ DICOM configuration

    @Test
    void dicomConfigurationIsForTheExistingManagersAndSystemAdministrators() {
        assertTrue(enforced.canConfigureDicom(as("ROLE_ADMIN", "GROUP_PRISM")));
        assertTrue(enforced.canConfigureDicom(as("ROLE_SYSTEM_ADMIN")));
        assertFalse(enforced.canConfigureDicom(as("ROLE_ADMIN")), "an admin outside PRISM is not a DICOM manager");
        assertFalse(enforced.canConfigureDicom(as("ROLE_USER", "GROUP_PRISM")));
    }

    @Test
    void listingDicomPeersAndRunningTheConnectionTestsNeedsNoMoreThanBefore() {
        assertTrue(enforced.canReadDicomConfig(as("ROLE_USER")));
        assertTrue(enforced.canReadDicomConfig(as("ROLE_SYSTEM_ADMIN")));
        assertFalse(enforced.canReadDicomConfig(as("ROLE_VIEWER")));
        assertFalse(enforced.canReadDicomConfig(as("GROUP_BMS")));

        assertTrue(enforced.canTestDicom(as("GROUP_BMS")));
        assertTrue(enforced.canTestDicom(as("ROLE_SYSTEM_ADMIN")));
        assertFalse(enforced.canTestDicom(as("ROLE_VIEWER")));
    }

    @Test
    void aSystemAdministratorStillCannotQueryOrRetrieveStudies() {
        // the study queries stay on canEditOrBms
        assertFalse(enforced.canEditOrBms(as("ROLE_SYSTEM_ADMIN")));
    }

    // ------------------------------------------------------------ notification recipients

    @Test
    void notificationRecipientsAreManagedByTheExistingManagersAndSystemAdministrators() {
        assertTrue(enforced.canManageRouting(as("ROLE_ADMIN", "GROUP_PRISM")));
        assertTrue(enforced.canManageRouting(as("ROLE_SYSTEM_ADMIN")));
        assertFalse(enforced.canManageRouting(as("ROLE_ADMIN")));
        assertFalse(enforced.canManageRouting(as("ROLE_USER", "GROUP_PRISM")));
    }

    // ------------------------------------------------------------ anonymous

    @Test
    void anonymousAndMissingAuthenticationAreRejectedEverywhere() {
        Authentication anonymous = new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS", "ROLE_ADMIN", "ROLE_SYSTEM_ADMIN"));

        for (Authentication who : new Authentication[] {anonymous, null}) {
            assertFalse(enforced.canManageUsers(who));
            assertFalse(enforced.canReadAdministrativeAudit(who));
            assertFalse(enforced.canConfigureDicom(who));
            assertFalse(enforced.canReadDicomConfig(who));
            assertFalse(enforced.canTestDicom(who));
        }
    }
}
