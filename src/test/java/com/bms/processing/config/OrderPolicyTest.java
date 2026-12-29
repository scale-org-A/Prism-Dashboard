package com.bms.processing.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.authority.AuthorityUtils;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Who may do what with patient orders (Phase 2.1, stage D), as one table of roles and organizations. BMS places and completes,
 * Prism fulfils, an ADMIN may do both, and SYSTEM_ADMIN implies nothing; holding several roles combines them.
 */
class OrderPolicyTest {

    private final AccessPolicy enforced = new AccessPolicy(true);
    private final AccessPolicy lever = new AccessPolicy(false);

    private static Authentication as(String... authorities) {
        return new TestingAuthenticationToken("someone", "n/a", authorities);
    }

    /** name of the account kind, then: view, request/complete, fulfil, cancel. */
    private static final Map<String, boolean[]> EXPECTED = new LinkedHashMap<>();

    private static final Map<String, String[]> ACCOUNTS = new LinkedHashMap<>();

    static {
        account("ADMIN", new String[] {"ROLE_ADMIN"}, true, true, true, true);
        account("ADMIN in PRISM", new String[] {"ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM"}, true, true, true, true);
        account("USER in PRISM", new String[] {"ROLE_USER", "GROUP_PRISM"}, true, false, true, false);
        account("USER in PRISM by role", new String[] {"ROLE_USER", "ROLE_PRISM"}, true, false, true, false);
        account("USER in BMS", new String[] {"ROLE_USER", "GROUP_BMS"}, true, true, false, true);
        account("BMS only", new String[] {"GROUP_BMS"}, true, true, false, true);
        account("BMS only by role", new String[] {"ROLE_BMS"}, true, true, false, true);
        account("PRISM only (no edit role)", new String[] {"GROUP_PRISM"}, true, false, false, false);
        account("USER in no organization", new String[] {"ROLE_USER"}, true, false, false, false);
        account("VIEWER", new String[] {"ROLE_VIEWER"}, true, false, false, false);
        account("VIEWER in PRISM", new String[] {"ROLE_VIEWER", "GROUP_PRISM"}, true, false, false, false);
        account("SYSTEM_ADMIN only", new String[] {"ROLE_SYSTEM_ADMIN"}, false, false, false, false);
        account("SYSTEM_ADMIN and USER in PRISM", new String[] {"ROLE_SYSTEM_ADMIN", "ROLE_USER", "GROUP_PRISM"}, true, false, true, false);
        account("SYSTEM_ADMIN and ADMIN", new String[] {"ROLE_SYSTEM_ADMIN", "ROLE_ADMIN"}, true, true, true, true);
        account("no roles at all", new String[] {}, false, false, false, false);
    }

    private static void account(String name, String[] authorities, boolean view, boolean request, boolean fulfil, boolean cancel) {
        ACCOUNTS.put(name, authorities);
        EXPECTED.put(name, new boolean[] {view, request, fulfil, cancel});
    }

    @Test
    void everyKindOfAccountGetsExactlyItsOrderRights() {
        for (var entry : ACCOUNTS.entrySet()) {
            Authentication who = as(entry.getValue());
            boolean[] expected = EXPECTED.get(entry.getKey());

            assertEquals(expected[0], enforced.canViewOrders(who), entry.getKey() + ": view");
            assertEquals(expected[1], enforced.canRequestOrders(who), entry.getKey() + ": place and complete");
            assertEquals(expected[2], enforced.canFulfilOrders(who), entry.getKey() + ": fulfil");
            assertEquals(expected[3], enforced.canCancelOrders(who), entry.getKey() + ": cancel");
        }
    }

    @Test
    void anAdminHoldingSystemAdminTooOrTheOtherWayRoundKeepsTheAdministratorsRights() {
        assertTrue(enforced.canRequestOrders(as("ROLE_ADMIN", "ROLE_SYSTEM_ADMIN")));
        assertTrue(enforced.canFulfilOrders(as("ROLE_SYSTEM_ADMIN", "ROLE_ADMIN")));
        assertFalse(enforced.canFulfilOrders(as("ROLE_SYSTEM_ADMIN")), "SYSTEM_ADMIN alone implies nothing");
    }

    @Test
    void nobodyUnauthenticatedHasAnyOrderRight() {
        Authentication anonymous = new AnonymousAuthenticationToken("key", "anonymous", AuthorityUtils.createAuthorityList("ROLE_ANONYMOUS"));

        for (Authentication who : new Authentication[] {null, anonymous}) {
            assertFalse(enforced.canViewOrders(who));
            assertFalse(enforced.canRequestOrders(who));
            assertFalse(enforced.canFulfilOrders(who));
            assertFalse(enforced.canCancelOrders(who));
            assertFalse(enforced.isBmsUser(who));
        }
    }

    @Test
    void theEmergencyLeverNeverOpensOrderActionsToAccountsWithoutRoles() {
        Authentication roleless = as("ROLE_NOBODY");

        assertFalse(lever.canRequestOrders(roleless), "orders are new: there is no legacy account to keep working");
        assertFalse(lever.canFulfilOrders(roleless));
        assertFalse(lever.canCancelOrders(roleless));
        assertTrue(lever.canViewOrders(roleless), "reading follows the existing read rule, which the lever does open");
    }

    @Test
    void theOrganizationCheckSeesRolesAndGroupsAlike() {
        assertTrue(enforced.isBmsUser(as("GROUP_BMS")));
        assertTrue(enforced.isBmsUser(as("ROLE_BMS")));
        assertFalse(enforced.isBmsUser(as("GROUP_PRISM")));
        assertFalse(enforced.isBmsUser(as("ROLE_ADMIN")), "an administrator is not thereby a BMS user");
    }
}
