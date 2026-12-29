package com.bms.processing.db;

import com.sun.net.httpserver.HttpServer;
import com.vaadin.flow.router.Route;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.lang.reflect.Constructor;
import java.lang.reflect.Parameter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Loads the complete application (security, JPA on a migrated PostgreSQL, Flyway-free, Vaadin) and checks that
 * every service bean exists and every {@code @Route} view's constructor dependencies can be satisfied. Slice tests
 * cannot catch a missing or ambiguous bean in a view; this can. Keycloak is replaced by a stub discovery document.
 * Runs only against a disposable PostgreSQL (see {@link MigrationCompatibilityTest}).
 */
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@SpringBootTest(properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=false",
        "vaadin.launch-browser=false",
        "spring.datasource.password=test-db-secret",
        "spring.security.oauth2.client.registration.keycloak.client-secret=test-kc-secret",
        "spring.jpa.show-sql=false"
})
@AutoConfigureMockMvc
class ApplicationContextWiringTest {

    private static final String ADMIN_URL = System.getenv("PRISM_TEST_PG_ADMIN_URL");
    private static final String USER = System.getenv("PRISM_TEST_PG_USER");
    private static final String PASSWORD = System.getenv().getOrDefault("PRISM_TEST_PG_PASSWORD", "");

    private static String database;
    private static HttpServer oidcStub;

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        database = "prism_ctx_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

        try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
             Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE \"" + database + "\"");
        }

        String url = ADMIN_URL.substring(0, ADMIN_URL.lastIndexOf('/') + 1) + database;
        Flyway.configure().dataSource(url, USER, PASSWORD).locations("classpath:db/migration").load().migrate();

        oidcStub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        String issuer = "http://127.0.0.1:" + oidcStub.getAddress().getPort() + "/realms/prism";
        oidcStub.createContext("/realms/prism/.well-known/openid-configuration", exchange -> {
            byte[] body = ("{\"issuer\":\"" + issuer + "\","
                    + "\"authorization_endpoint\":\"" + issuer + "/protocol/openid-connect/auth\","
                    + "\"token_endpoint\":\"" + issuer + "/protocol/openid-connect/token\","
                    + "\"userinfo_endpoint\":\"" + issuer + "/protocol/openid-connect/userinfo\","
                    + "\"jwks_uri\":\"" + issuer + "/protocol/openid-connect/certs\","
                    + "\"subject_types_supported\":[\"public\"],"
                    + "\"id_token_signing_alg_values_supported\":[\"RS256\"],"
                    + "\"response_types_supported\":[\"code\"],"
                    + "\"grant_types_supported\":[\"authorization_code\"]}").getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        oidcStub.start();

        Path storage = Files.createTempDirectory("prism-ctx-storage");

        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.security.oauth2.client.provider.keycloak.issuer-uri", () -> issuer);
        registry.add("prism.files.storage-path", storage::toString);
    }

    @AfterAll
    static void cleanUp() throws Exception {
        if (oidcStub != null) {
            oidcStub.stop(0);
        }

        if (database != null) {
            try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
                 Statement s = c.createStatement()) {
                s.execute("DROP DATABASE IF EXISTS \"" + database + "\" WITH (FORCE)");
            }
        }
    }

    @Autowired
    ApplicationContext context;

    @Autowired
    MockMvc mvc;

    @Test
    void theWholeApplicationStartsWithEntitiesValidatedAgainstTheMigratedSchema() {
        assertTrue(context.getBeanDefinitionCount() > 100);
    }

    @Test
    void everyRouteViewHasSatisfiableConstructorDependencies() throws Exception {
        var scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Route.class));

        List<String> problems = new ArrayList<>();
        int routes = 0;

        for (var candidate : scanner.findCandidateComponents("com.bms.processing")) {
            Class<?> view = Class.forName(candidate.getBeanClassName());
            routes++;

            Constructor<?>[] constructors = view.getConstructors();

            if (constructors.length != 1) {
                problems.add(view.getSimpleName() + " should have exactly one public constructor");
                continue;
            }

            for (Parameter parameter : constructors[0].getParameters()) {
                if (parameter.isAnnotationPresent(Value.class)) {
                    continue;
                }

                int candidates = context.getBeanNamesForType(parameter.getType()).length;

                if (candidates != 1) {
                    problems.add(view.getSimpleName() + " parameter " + parameter.getType().getSimpleName()
                            + " has " + candidates + " candidate beans");
                }
            }
        }

        assertTrue(routes >= 11, "expected the application's route views to be discovered, found " + routes);
        assertEquals(List.of(), problems);
    }

    // ------------------------------------------------------------ the real security chain, end to end

    @Test
    void sharePagesAreReachableWithoutLoginAndCarryStrictSecurityHeaders() throws Exception {
        mvc.perform(get("/share/not-a-real-token"))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("Invalid secure share")))
                .andExpect(header().string("Content-Security-Policy", containsString("default-src 'none'")))
                .andExpect(header().string("Referrer-Policy", "no-referrer"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"));
    }

    @Test
    void shareFormPostsWithoutACsrfTokenAreRejected() throws Exception {
        mvc.perform(post("/share/not-a-real-token/code"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/share/not-a-real-token/verify").param("code", "123456"))
                .andExpect(status().isForbidden());

        // with a token the request is processed (and fails on the unknown link, redirecting back)
        mvc.perform(post("/share/not-a-real-token/code").with(csrf()))
                .andExpect(status().is3xxRedirection());
    }

    @Test
    void fileEndpointsDenyAnUnverifiedVisitorWithAPlain403() throws Exception {
        mvc.perform(get("/share/not-a-real-token/files/1/download"))
                .andExpect(status().isForbidden())
                .andExpect(header().string("Content-Security-Policy", containsString("frame-ancestors 'none'")));
    }

    @Test
    void shareEndpointsAreRateLimitedPerClientAddress() throws Exception {
        int rejected = 0;

        for (int i = 0; i < 80; i++) {
            int status = mvc.perform(get("/share/not-a-real-token").with(request -> {
                request.setRemoteAddr("10.9.9.9");
                return request;
            })).andReturn().getResponse().getStatus();

            if (status == 429) {
                rejected++;
            }
        }

        assertTrue(rejected >= 15, "expected the 61st+ request in a minute to be refused, rejected=" + rejected);
    }

    @Test
    void securityAndAuthorizationBeansArePresent() {
        for (String bean : List.of("access", "correctionPolicy")) {
            assertTrue(context.containsBean(bean), bean);
        }

        assertFalse(context.getBeansOfType(org.springframework.security.web.SecurityFilterChain.class).isEmpty());
        assertEquals(3, context.getBeansOfType(org.springframework.security.web.SecurityFilterChain.class).size(),
                "one chain for /api/intake/** (machine to machine), one for /share/** and one for the application");
    }
}
