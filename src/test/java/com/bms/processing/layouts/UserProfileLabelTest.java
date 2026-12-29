package com.bms.processing.layouts;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** The sidebar profile label: derived from roles and organization groups only, and never a guessed organization. */
class UserProfileLabelTest {

    private static String label(String... authorities) {
        return UserProfileLabel.of(Arrays.stream(authorities).map(SimpleGrantedAuthority::new).toList()).text();
    }

    @Test
    void everyRoleAndOrganizationCombinationHasItsOwnLabel() {
        assertEquals("System Admin", label("ROLE_SYSTEM_ADMIN"));
        assertEquals("Prism Admin", label("ROLE_ADMIN", "GROUP_PRISM"));
        assertEquals("BMS Admin", label("ROLE_ADMIN", "GROUP_BMS"));
        assertEquals("Prism User", label("ROLE_USER", "GROUP_PRISM"));
        assertEquals("BMS User", label("ROLE_USER", "GROUP_BMS"));
        assertEquals("Viewer", label("ROLE_VIEWER"));
    }

    @Test
    void theHighestRoleWinsAndASystemAdministratorIsOneWhateverTheOrganization() {
        assertEquals("System Admin", label("ROLE_SYSTEM_ADMIN", "ROLE_ADMIN", "ROLE_USER", "ROLE_VIEWER", "GROUP_PRISM"));
        assertEquals("System Admin", label("ROLE_USER", "GROUP_BMS", "ROLE_SYSTEM_ADMIN"));
        assertEquals("BMS Admin", label("ROLE_USER", "ROLE_ADMIN", "GROUP_BMS"), "ADMIN outranks USER");
        assertEquals("Prism User", label("ROLE_VIEWER", "ROLE_USER", "GROUP_PRISM"), "USER outranks VIEWER");
    }

    @Test
    void aViewerIsAViewerInAnyOrganization() {
        assertEquals("Viewer", label("ROLE_VIEWER", "GROUP_BMS"));
        assertEquals("Viewer", label("ROLE_VIEWER", "GROUP_PRISM"));
        assertEquals("Viewer", label("ROLE_VIEWER", "GROUP_PRISM", "GROUP_BMS"));
    }

    @Test
    void noOrganizationShowsTheRoleAlone() {
        assertEquals("Admin", label("ROLE_ADMIN"));
        assertEquals("User", label("ROLE_USER"));
    }

    @Test
    void conflictingOrganizationsDoNotPickOne() {
        UserProfileLabel.Label admin = UserProfileLabel.of(List.of(new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority("GROUP_PRISM"), new SimpleGrantedAuthority("GROUP_BMS")));

        assertEquals("Admin", admin.text());
        assertFalse(admin.text().contains("BMS") || admin.text().contains("Prism"));
        assertEquals("User", label("ROLE_USER", "GROUP_BMS", "GROUP_PRISM"));
        assertEquals("User", label("ROLE_USER", "GROUP_BMS", "ROLE_PRISM"), "the legacy organization roles count the same way the access rules read them");
    }

    @Test
    void unrecognizedGroupsAreNotAnOrganization() {
        assertEquals("User", label("ROLE_USER", "GROUP_ORGS/BMS"), "a nested or look-alike group is not BMS");
        assertEquals("Admin", label("ROLE_ADMIN", "GROUP_BMS-WEST"));
        assertEquals("User", label("ROLE_USER", "GROUP_PRISMATIC"));
    }

    @Test
    void anAccountWithoutAnApplicationRoleSaysOnlyWhatIsKnown() {
        assertEquals("BMS Member", label("GROUP_BMS"));
        assertEquals("Prism Member", label("GROUP_PRISM"));
        assertEquals("No role assigned", label());
        assertEquals("No role assigned", label("GROUP_PRISM", "GROUP_BMS"));
        assertEquals("No role assigned", UserProfileLabel.of(null).text());
    }

    @Test
    void theOrganizationIsNeverTakenFromAName() {
        // only authorities are read; a label cannot depend on a username or an e-mail address because none is passed in
        assertEquals("Admin", label("ROLE_ADMIN", "ROLE_BMS_FAN"));
        assertEquals("User", label("ROLE_USER", "ROLE_PRISM_ISH"));
    }

    @Test
    void theTooltipSaysWhyWhenOrganizationIsAmbiguous() {
        UserProfileLabel.Label label = UserProfileLabel.of(List.of(new SimpleGrantedAuthority("ROLE_ADMIN"),
                new SimpleGrantedAuthority("GROUP_PRISM"), new SimpleGrantedAuthority("GROUP_BMS")));

        assertEquals("Admin (member of more than one organization)", label.detail());
    }
}
