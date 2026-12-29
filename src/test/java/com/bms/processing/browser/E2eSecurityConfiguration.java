package com.bms.processing.browser;

import com.vaadin.flow.spring.security.VaadinSecurityConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.core.annotation.Order;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AuthenticationProvider;
import org.springframework.security.authentication.BadCredentialsException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.authentication.OAuth2AuthenticationToken;
import org.springframework.security.oauth2.core.oidc.OidcIdToken;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.stereotype.Controller;
import org.springframework.boot.test.context.TestComponent;
import org.springframework.web.bind.annotation.ResponseBody;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * TEST-ONLY identity provider for the browser acceptance tests. It lives in src/test so it is not part of the
 * application artifact, and it replaces ONLY the Keycloak login: the same Vaadin security configurer, the same
 * method security ({@code @PreAuthorize}) and the same CSRF protection stay in force. The signed-in principal is an
 * OIDC user with a stable subject, name and email and the same {@code ROLE_*}/{@code GROUP_*} authorities Keycloak
 * would give, so the application behaves as it does after a real login. Keycloak itself is NOT exercised by these
 * tests (none is available here); the Phase 2 report says so.
 */
// @TestConfiguration (not @Configuration): component scanning must NOT pick this up in other Spring Boot tests.
@TestConfiguration
public class E2eSecurityConfiguration {

    public static final String PASSWORD = "e2e-password";

    /** username -> authorities. */
    private static final Map<String, String[]> USERS = new LinkedHashMap<>();

    static {
        USERS.put("e2e-admin", new String[] {"ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM", "GROUP_BMS"});
        // an administrator who belongs to BMS only: may manage users, but only inside BMS
        USERS.put("e2e-boss-bms", new String[] {"ROLE_ADMIN", "ROLE_USER", "GROUP_BMS"});
        USERS.put("e2e-sysadmin", new String[] {"ROLE_SYSTEM_ADMIN", "ROLE_ADMIN", "ROLE_USER", "GROUP_PRISM"});
        // a system administrator who belongs to BMS only: may set credentials for BMS people but not PRISM people
        USERS.put("e2e-sys-bms", new String[] {"ROLE_SYSTEM_ADMIN", "GROUP_BMS"});
        USERS.put("e2e-sysonly", new String[] {"ROLE_SYSTEM_ADMIN"});
        USERS.put("e2e-user", new String[] {"ROLE_USER"});
        USERS.put("e2e-prism", new String[] {"ROLE_USER", "GROUP_PRISM"});
        USERS.put("e2e-prism2", new String[] {"ROLE_USER", "GROUP_PRISM"});
        USERS.put("e2e-user2", new String[] {"ROLE_USER"});
        USERS.put("e2e-viewer", new String[] {"ROLE_VIEWER"});
        USERS.put("e2e-bms", new String[] {"GROUP_BMS"});
        USERS.put("e2e-norole", new String[0]);
        // one account for each role and organization the sidebar profile label names; "zeta" keeps the display names clear of the others
        USERS.put("e2e-zeta-padmin", new String[] {"ROLE_ADMIN", "GROUP_PRISM"});
        USERS.put("e2e-zeta-buser", new String[] {"ROLE_USER", "GROUP_BMS"});
    }

    /** The Keycloak-style subject the application sees for a synthetic user. */
    public static String subjectOf(String username) {
        return "e2e-sub-" + username;
    }

    /** Keycloak's Admin API is not available here, so user management talks to this stand-in (off until a test switches it on). */
    @Bean
    @org.springframework.context.annotation.Primary
    FakeKeycloakAdminClient e2eKeycloakAdminClient() {
        return new FakeKeycloakAdminClient();
    }

    @Bean
    @Order(2)
    SecurityFilterChain e2eSecurityFilterChain(HttpSecurity http) throws Exception {
        http.with(VaadinSecurityConfigurer.vaadin(), vaadin -> vaadin.loginView("/e2e-login"));

        return http.build();
    }

    @Bean
    AuthenticationProvider e2eAuthenticationProvider() {
        return new AuthenticationProvider() {
            @Override
            public Authentication authenticate(Authentication authentication) {
                String name = authentication.getName();
                String[] granted = USERS.get(name);

                if (granted == null || !PASSWORD.equals(String.valueOf(authentication.getCredentials()))) {
                    throw new BadCredentialsException("Bad credentials");
                }

                List<GrantedAuthority> authorities = Arrays.stream(granted)
                        .<GrantedAuthority>map(SimpleGrantedAuthority::new)
                        .toList();

                Instant now = Instant.now();
                OidcIdToken token = OidcIdToken.withTokenValue("e2e-token")
                        .subject(subjectOf(name))
                        .claim("preferred_username", name)
                        .claim("name", "E2E " + name.substring("e2e-".length()))
                        .claim("email", name + "@example.test")
                        .issuedAt(now)
                        .expiresAt(now.plusSeconds(3600))
                        .build();

                return new OAuth2AuthenticationToken(
                        new DefaultOidcUser(authorities, token, "preferred_username"), authorities, "keycloak");
            }

            @Override
            public boolean supports(Class<?> authentication) {
                return UsernamePasswordAuthenticationToken.class.isAssignableFrom(authentication);
            }
        };
    }

    /** Registered as a member class of this configuration; @TestComponent keeps component scanning from picking it up elsewhere. */
    @TestComponent
    @Controller
    static class LoginPage {
        @GetMapping(value = "/e2e-login", produces = MediaType.TEXT_HTML_VALUE)
        @ResponseBody
        String page(CsrfToken csrf) {
            return "<!doctype html><html><head><title>E2E sign in</title></head><body>"
                    + "<form method=\"post\" action=\"/e2e-login\">"
                    + "<input type=\"hidden\" name=\"" + csrf.getParameterName() + "\" value=\"" + csrf.getToken() + "\"/>"
                    + "<label>Username <input name=\"username\" id=\"username\"/></label>"
                    + "<label>Password <input name=\"password\" id=\"password\" type=\"password\"/></label>"
                    + "<button type=\"submit\" id=\"signin\">Sign in</button>"
                    + "</form></body></html>";
        }
    }
}
