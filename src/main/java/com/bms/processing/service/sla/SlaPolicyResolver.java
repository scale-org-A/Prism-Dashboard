package com.bms.processing.service.sla;

import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.SlaStage;
import com.bms.processing.model.Vendor;

import java.util.Comparator;
import java.util.List;
import java.util.Optional;

/** Picks the policy that applies to a case: the most specific enabled match, site before organization before global. */
public final class SlaPolicyResolver {

    private SlaPolicyResolver() {
    }

    public static Optional<SlaPolicyEntity> resolve(
            List<SlaPolicyEntity> policies,
            SlaStage stage,
            Vendor vendor,
            String siteName,
            String organization
    ) {
        return policies.stream()
                .filter(SlaPolicyEntity::isEnabled)
                .filter(p -> p.getStage() == stage)
                .filter(p -> stage != SlaStage.THIRD_PARTY || p.getVendor() == null || p.getVendor() == vendor)
                .filter(p -> p.getSiteName() == null || p.getSiteName().isBlank() || same(p.getSiteName(), siteName))
                .filter(p -> p.getOrganization() == null || p.getOrganization().isBlank() || same(p.getOrganization(), organization))
                .max(Comparator.comparingInt(SlaPolicyEntity::specificity)
                        .thenComparingInt(p -> p.getVendor() != null ? 1 : 0)
                        .thenComparing(p -> p.getId() == null ? 0L : -p.getId()));
    }

    private static boolean same(String a, String b) {
        return b != null && a.trim().equalsIgnoreCase(b.trim());
    }
}
