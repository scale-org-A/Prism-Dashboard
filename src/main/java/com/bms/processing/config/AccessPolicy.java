package com.bms.processing.config;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.stereotype.Component;

import java.util.Set;
import java.util.stream.Collectors;

/**
 * The role rules for the service layer, referenced from {@code @PreAuthorize("@access.canEdit(authentication)")}.
 *
 * The UI hides controls, but hiding is not security: these rules are enforced where the data is read or changed,
 * so a crafted request or a forgotten UI check cannot bypass them.
 *
 * <ul>
 *   <li><b>read</b> - ADMIN, USER or VIEWER (any account with an application role)</li>
 *   <li><b>edit</b> - ADMIN or USER. VIEWER is read-only.</li>
 *   <li><b>edit or BMS</b> - edit, plus the BMS organization, which completes cases and records final notes</li>
 *   <li><b>invoice</b> - ADMIN or BMS, matching the existing Invoice Sent screen rule</li>
 *   <li><b>manage notifications / DICOM</b> - ADMIN who is also in the PRISM organization, matching the existing pages</li>
 * </ul>
 *
 * BMS and PRISM are recognised either as a realm role or as a Keycloak group.
 *
 * {@code prism.security.service-role-enforcement=false} switches the role checks off (authentication is still
 * required). It exists only as an emergency lever for a deployment whose accounts have no application roles yet;
 * a warning is logged at startup when it is used, and it should never stay off.
 */
@Component("access")
public class AccessPolicy {

    private static final Logger log = LoggerFactory.getLogger(AccessPolicy.class);

    private final boolean enforce;

    public AccessPolicy(
            @Value("${prism.security.service-role-enforcement:true}") boolean enforce
    ) {
        this.enforce = enforce;

        if (!enforce) {
            log.warn("Service-layer role enforcement is DISABLED (prism.security.service-role-enforcement=false). "
                    + "Any authenticated account can read and change patient data. Re-enable it.");
        }
    }

    public boolean isAdmin(Authentication authentication) {
        return authenticated(authentication) && (!enforce || has(authentication, "ROLE_ADMIN"));
    }

    public boolean canRead(Authentication authentication) {
        return authenticated(authentication)
                && (!enforce
                        || hasAny(authentication, "ROLE_ADMIN", "ROLE_USER", "ROLE_VIEWER")
                        || isBms(authentication)
                        || isPrism(authentication));
    }

    public boolean canEdit(Authentication authentication) {
        return authenticated(authentication)
                && (!enforce || hasAny(authentication, "ROLE_ADMIN", "ROLE_USER"));
    }

    public boolean canEditOrBms(Authentication authentication) {
        return authenticated(authentication)
                && (!enforce || canEdit(authentication) || isBms(authentication));
    }

    public boolean canEditInvoice(Authentication authentication) {
        return authenticated(authentication)
                && (!enforce || has(authentication, "ROLE_ADMIN") || isBms(authentication));
    }

    public boolean canManageNotifications(Authentication authentication) {
        return authenticated(authentication)
                && (!enforce || (has(authentication, "ROLE_ADMIN") && isPrism(authentication)));
    }

    /**
     * Assigning the person who handles a case: Prism staff who edit cases while Prism is responsible, BMS staff while BMS is,
     * and administrators. This is the door; the service then checks the organization that is responsible for the case.
     * Not affected by prism.security.service-role-enforcement=false: team assignment is new, so there is no legacy account to keep working.
     */
    public boolean canAssignCases(Authentication authentication) {
        return authenticated(authentication)
                && (hasAny(authentication, "ROLE_ADMIN", "ROLE_USER") || isBms(authentication));
    }

    public boolean canManageDicom(Authentication authentication) {
        return canManageNotifications(authentication);
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 2. SYSTEM_ADMIN is a separate role, not a super-set of ADMIN: it does not read or edit patient
    // data by itself. It is deliberately NOT affected by prism.security.service-role-enforcement=false:
    // that emergency lever exists for legacy accounts that have no roles, and none of these capabilities
    // existed before, so there is nothing to keep working.
    // ---------------------------------------------------------------------------------------------

    /** Integration, discovery, global SLA, escalation and health configuration; administrative monitoring. */
    public boolean isSystemAdmin(Authentication authentication) {
        return authenticated(authentication) && has(authentication, "ROLE_SYSTEM_ADMIN");
    }

    /** Site/organization-scoped configuration: protocol rules, scoped SLA policies. ADMIN or SYSTEM_ADMIN. */
    public boolean canAdminister(Authentication authentication) {
        return authenticated(authentication)
                && (isSystemAdmin(authentication) || !enforce || has(authentication, "ROLE_ADMIN"));
    }

    /** Reading operational (non-patient) state such as queues counts: any application user or a system administrator. */
    public boolean canReadOperations(Authentication authentication) {
        return canRead(authentication) || isSystemAdmin(authentication);
    }

    /** Who receives which notifications and the email outbox: the existing notification managers, or a system administrator. */
    public boolean canManageRouting(Authentication authentication) {
        return canManageNotifications(authentication) || isSystemAdmin(authentication);
    }

    /**
     * 10182026: notification automation rules, recipient groups and email templates, including test emails and the delivery history.
     * Today the same people who manage routing (an ADMIN in the PRISM organization, or a SYSTEM_ADMIN). A separate door, so the two can
     * be told apart later without touching the services.
     */
    public boolean canManageAutomation(Authentication authentication) {
        return canManageRouting(authentication);
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 2.1. Pages under Administration. A person who holds both ADMIN and SYSTEM_ADMIN gets both sets of rights.
    // ---------------------------------------------------------------------------------------------

    /**
     * Account administration (Keycloak users): ADMIN or SYSTEM_ADMIN. Which roles each may grant is decided in
     * KeycloakUserService: only an ADMIN may change ADMIN accounts, only a SYSTEM_ADMIN may change SYSTEM_ADMIN accounts.
     */
    public boolean canManageUsers(Authentication authentication) {
        return authenticated(authentication) && (has(authentication, "ROLE_ADMIN") || isSystemAdmin(authentication));
    }

    /**
     * 10192026 Setting a temporary password for someone else's account: system administrators only, for now. A separate door, so it can
     * be widened later without touching the service. Like the other SYSTEM_ADMIN rules it ignores prism.security.service-role-enforcement.
     */
    public boolean canSetPasswords(Authentication authentication) {
        return isSystemAdmin(authentication);
    }

    /**
     * Audit events that belong to no case: configuration, account and system events. They carry no patient data, so a
     * system administrator, who reads none, may read them. Events tied to a case need {@link #isAdmin}.
     */
    public boolean canReadAdministrativeAudit(Authentication authentication) {
        return authenticated(authentication) && (has(authentication, "ROLE_ADMIN") || isSystemAdmin(authentication));
    }

    /**
     * Reading and changing the DICOM peer configuration: the existing managers (ADMIN in PRISM) or a system administrator.
     * Connection settings are infrastructure, not patient data; reading or moving studies stays with the clinical roles.
     */
    public boolean canConfigureDicom(Authentication authentication) {
        return canManageDicom(authentication) || isSystemAdmin(authentication);
    }

    /** Listing the configured peers (for the configuration page): everyone who edits cases, or a system administrator. */
    public boolean canReadDicomConfig(Authentication authentication) {
        return canEdit(authentication) || isSystemAdmin(authentication);
    }

    /** The connection tests on the configuration page (C-ECHO and placeholders; no study is read or moved). */
    public boolean canTestDicom(Authentication authentication) {
        return canEditOrBms(authentication) || isSystemAdmin(authentication);
    }

    // ---------------------------------------------------------------------------------------------
    // Phase 2.1, stage D. Patient orders. BMS asks and completes, Prism fulfils; ADMIN may act on both sides. Like the
    // SYSTEM_ADMIN rules these are not affected by prism.security.service-role-enforcement=false: orders are new, so there
    // is no legacy account to keep working.
    // ---------------------------------------------------------------------------------------------

    /** Seeing orders and their history: anyone who may read cases. */
    public boolean canViewOrders(Authentication authentication) {
        return canRead(authentication);
    }

    /** Placing an order and completing it once Prism has handed it over: the BMS organization, or an ADMIN. */
    public boolean canRequestOrders(Authentication authentication) {
        return authenticated(authentication) && (isBms(authentication) || has(authentication, "ROLE_ADMIN"));
    }

    /** Claiming, blocking, uploading to and submitting an order: Prism staff who edit cases, or an ADMIN. */
    public boolean canFulfilOrders(Authentication authentication) {
        return authenticated(authentication)
                && (has(authentication, "ROLE_ADMIN")
                        || (isPrism(authentication) && hasAny(authentication, "ROLE_ADMIN", "ROLE_USER")));
    }

    /** Cancelling an order; the service also limits who may cancel which order. */
    public boolean canCancelOrders(Authentication authentication) {
        return canRequestOrders(authentication);
    }

    /** The BMS organization (realm role or group). Used by the service to tell BMS's own orders and actions apart. */
    public boolean isBmsUser(Authentication authentication) {
        return authenticated(authentication) && isBms(authentication);
    }

    private boolean isBms(Authentication authentication) {
        return hasAny(authentication, "ROLE_BMS", "GROUP_BMS");
    }

    private boolean isPrism(Authentication authentication) {
        return hasAny(authentication, "ROLE_PRISM", "GROUP_PRISM");
    }

    private static boolean authenticated(Authentication authentication) {
        return authentication != null
                && authentication.isAuthenticated()
                && !(authentication instanceof org.springframework.security.authentication.AnonymousAuthenticationToken);
    }

    private static boolean has(Authentication authentication, String authority) {
        return authorities(authentication).contains(authority);
    }

    private static boolean hasAny(Authentication authentication, String... wanted) {
        Set<String> granted = authorities(authentication);

        for (String authority : wanted) {
            if (granted.contains(authority)) {
                return true;
            }
        }

        return false;
    }

    private static Set<String> authorities(Authentication authentication) {
        return authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .collect(Collectors.toSet());
    }
}
