package com.bms.processing.service;

import com.bms.processing.entity.CaseRecordEntity;
import org.springframework.stereotype.Component;

import java.util.Set;

/**
 * Seam for organization-based patient access control.
 *
 * Decision: organization membership (Keycloak groups) is mapped and available, but patient visibility is
 * NOT restricted by it yet, because patient ownership and cross-organization rules are not finalized.
 * The only implementation therefore allows everything, which preserves today's behaviour exactly.
 *
 * When the rules are decided, replace {@link Permissive} with an implementation that compares
 * {@link CaseRecordEntity#getOwnerGroup()} with the caller's groups, and call {@link #canAccess} from the
 * service layer (not only the UI) at the same places that currently filter by deletion status.
 */
public interface OrganizationAccessPolicy {

    boolean canAccess(CaseRecordEntity record, Set<String> callerGroups);

    @Component
    class Permissive implements OrganizationAccessPolicy {
        @Override
        public boolean canAccess(CaseRecordEntity record, Set<String> callerGroups) {
            return true;
        }
    }
}
