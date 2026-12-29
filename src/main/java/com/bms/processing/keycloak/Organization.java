package com.bms.processing.keycloak;

import java.util.Arrays;
import java.util.Optional;

/**
 * 10192026 The two organizations a human account belongs to. Membership is the Keycloak group of the same name
 * ({@code /PRISM}, {@code /BMS}); the application reads it back as {@code GROUP_PRISM} / {@code GROUP_BMS}.
 *
 * An ordinary account belongs to exactly one. Prism creates accounts with one and changes it only through
 * {@link KeycloakUserService#changeOrganization}, which removes the old membership before adding the new one so an
 * account is never, even briefly, a member of both.
 */
public enum Organization {
    PRISM("PRISM", "/PRISM"),
    BMS("BMS", "/BMS");

    private final String label;
    private final String groupPath;

    Organization(String label, String groupPath) {
        this.label = label;
        this.groupPath = groupPath;
    }

    public String label() {
        return label;
    }

    public String groupPath() {
        return groupPath;
    }

    public static Optional<Organization> ofGroupPath(String path) {
        return Arrays.stream(values()).filter(o -> o.groupPath.equals(path)).findFirst();
    }

    public static boolean isOrganizationPath(String path) {
        return ofGroupPath(path).isPresent();
    }
}
