package com.bms.processing.config;

import com.vaadin.flow.spring.security.VaadinAwareSecurityContextHolderStrategyConfiguration;
import com.vaadin.flow.spring.security.VaadinSecurityConfigurer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserRequest;
import org.springframework.security.oauth2.client.oidc.userinfo.OidcUserService;
import org.springframework.security.oauth2.core.oidc.user.DefaultOidcUser;
import org.springframework.security.oauth2.core.oidc.user.OidcUser;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.core.annotation.Order;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Configuration
@EnableWebSecurity
// Without this, every @PreAuthorize in the service layer is silently ignored.
@EnableMethodSecurity
@Import(VaadinAwareSecurityContextHolderStrategyConfiguration.class)
public class SecurityConfig {

        @Bean
        public OidcUserService oidcUserService() {
                OidcUserService delegate = new OidcUserService();

                return new OidcUserService() {
                        @Override
                        public OidcUser loadUser(OidcUserRequest userRequest) {
                                OidcUser oidcUser = delegate.loadUser(userRequest);

                                Set<GrantedAuthority> authorities = new HashSet<>(oidcUser.getAuthorities());

                                // Same mapping as the JWT converter: realm roles -> ROLE_*, groups -> GROUP_*
                                authorities.addAll(KeycloakAuthorityMapper.fromClaims(oidcUser.getClaims()));

                                return new DefaultOidcUser(
                                        authorities,
                                        oidcUser.getIdToken(),
                                        oidcUser.getUserInfo(),
                                        "preferred_username"
                                );
                        }
                };
        }

        @Bean
        @Order(1)
        public SecurityFilterChain secureShareSecurityFilterChain(
                        HttpSecurity http
                ) throws Exception {

                // allow external secure share flow without Keycloak
                http.securityMatcher("/share/**");

                http.authorizeHttpRequests(auth ->
                        auth.anyRequest().permitAll()
                );

                return http.build();
        }

        /**
         * 10202026 The study-arrival relay (machine to machine): no login, no session, no CSRF token. What authenticates a caller is
         * {@code IntakeRelayFilter} (a bearer token whose digest is configured, an allowed address, rate limits); without it nothing is
         * accepted, so permitting the path here only keeps the browser login out of an API that has no browser.
         */
        @Bean
        @Order(0)
        public SecurityFilterChain intakeRelaySecurityFilterChain(HttpSecurity http) throws Exception {
                http.securityMatcher("/api/intake/**");
                http.csrf(csrf -> csrf.disable());
                http.sessionManagement(session -> session.sessionCreationPolicy(org.springframework.security.config.http.SessionCreationPolicy.STATELESS));
                http.authorizeHttpRequests(auth -> auth.anyRequest().permitAll());

                return http.build();
        }

        // 10162026 The Keycloak chain can be replaced only by setting prism.security.identity-provider to something
        // else. That exists solely so the automated browser tests (src/test) can sign in with fixed synthetic users;
        // no such alternative chain ships in the application. Role enforcement is unaffected.
        @Bean
        @Order(2)
        @org.springframework.boot.autoconfigure.condition.ConditionalOnProperty(
                name = "prism.security.identity-provider", havingValue = "keycloak", matchIfMissing = true)
        public SecurityFilterChain securityFilterChain(
                        HttpSecurity http
                ) throws Exception {

                http.oauth2Login(oauth2 ->
                        oauth2.userInfoEndpoint(userInfo ->
                                userInfo.oidcUserService(oidcUserService())
                        )
                );

                http.with(
                        VaadinSecurityConfigurer.vaadin(),
                        vaadin ->
                                vaadin.oauth2LoginPage(
                                        "/oauth2/authorization/keycloak"
                                )
                );

                return http.build();
        }
}