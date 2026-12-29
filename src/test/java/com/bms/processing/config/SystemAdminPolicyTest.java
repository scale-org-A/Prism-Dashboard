package com.bms.processing.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** SYSTEM_ADMIN is separate from ADMIN: neither implies the other, and the emergency lever never opens it. */
class SystemAdminPolicyTest {

    private final AccessPolicy enforced = new AccessPolicy(true);
    private final AccessPolicy lever = new AccessPolicy(false);

    private static Authentication as(String... authorities) {
        return new TestingAuthenticationToken("someone", "n/a", authorities);
    }

    @Test
    void anAdministratorIsNotASystemAdministrator() {
        assertFalse(enforced.isSystemAdmin(as("ROLE_ADMIN")));
        assertFalse(enforced.isSystemAdmin(as("ROLE_ADMIN", "GROUP_PRISM")));
        assertFalse(enforced.isSystemAdmin(as("ROLE_USER")));
        assertTrue(enforced.isSystemAdmin(as("ROLE_SYSTEM_ADMIN")));
    }

    @Test
    void aSystemAdministratorAloneCannotReadOrEditPatientData() {
        Authentication systemAdmin = as("ROLE_SYSTEM_ADMIN");

        assertFalse(enforced.canRead(systemAdmin));
        assertFalse(enforced.canEdit(systemAdmin));
        assertFalse(enforced.isAdmin(systemAdmin));
        assertTrue(enforced.canReadOperations(systemAdmin), "may see operational (non-patient) state");
    }

    @Test
    void scopedConfigurationNeedsAdminOrSystemAdminButNotUser() {
        assertTrue(enforced.canAdminister(as("ROLE_ADMIN")));
        assertTrue(enforced.canAdminister(as("ROLE_SYSTEM_ADMIN")));
        assertFalse(enforced.canAdminister(as("ROLE_USER")));
        assertFalse(enforced.canAdminister(as("ROLE_VIEWER")));
        assertFalse(enforced.canAdminister(as("GROUP_PRISM")));
    }

    @Test
    void theEmergencyLeverNeverOpensSystemAdminCapabilities() {
        Authentication nobody = as("ROLE_NOBODY");

        assertFalse(lever.isSystemAdmin(nobody), "legacy accounts without roles do not become system administrators");
        assertTrue(lever.canRead(nobody), "the lever still keeps the old read behaviour");
        assertTrue(lever.isSystemAdmin(as("ROLE_SYSTEM_ADMIN")));
    }

    @Test
    void anonymousAndMissingAuthenticationAreRejected() {
        Authentication anonymous = new AnonymousAuthenticationToken(
                "key", "anonymousUser", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS", "ROLE_SYSTEM_ADMIN"));

        assertFalse(enforced.isSystemAdmin(anonymous));
        assertFalse(enforced.isSystemAdmin(null));
        assertFalse(enforced.canAdminister(null));
        assertFalse(lever.canReadOperations(null));
    }
}
