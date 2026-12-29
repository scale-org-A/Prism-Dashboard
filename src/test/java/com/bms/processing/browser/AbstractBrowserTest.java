package com.bms.processing.browser;

import com.microsoft.playwright.Browser;
import com.microsoft.playwright.BrowserContext;
import com.microsoft.playwright.BrowserType;
import com.microsoft.playwright.Page;
import com.microsoft.playwright.Playwright;
import com.sun.net.httpserver.HttpServer;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.AfterTestExecutionCallback;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.RegisterExtension;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.repository.CaseRecordRepository;
import com.bms.processing.service.EmailService;
import com.bms.processing.support.SyntheticData;
import org.springframework.test.context.DynamicPropertySource;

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
import java.util.regex.Pattern;

/**
 * Base for browser acceptance tests. Starts the REAL application (Vaadin, JPA on a database built only by the Flyway
 * migrations and validated by Hibernate, method security, CSRF) on a random port against a DISPOSABLE PostgreSQL, and
 * drives it with Playwright in the installed Microsoft Edge.
 *
 * Opt-in because it is slow: set {@code PRISM_E2E=true} together with {@code PRISM_TEST_PG_ADMIN_URL} and
 * {@code PRISM_TEST_PG_USER}. It never touches the operational database: it creates and drops its own database, the
 * mail host is unreachable on purpose, and no DICOM peer is configured.
 */
@EnabledIfEnvironmentVariable(named = "PRISM_E2E", matches = "true")
@EnabledIfEnvironmentVariable(named = "PRISM_TEST_PG_ADMIN_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.flyway.enabled=false",
        "spring.jpa.show-sql=false",
        "vaadin.launch-browser=false",
        "prism.security.identity-provider=test",
        "spring.datasource.password=test-db-secret",
        "spring.security.oauth2.client.registration.keycloak.client-secret=test-kc-secret",
        // unreachable on purpose: nothing may leave this machine
        "spring.mail.host=127.0.0.1",
        "spring.mail.port=1",
        // the health job would otherwise record a check in the middle of a test that counts results
        "prism.health.scheduler-initial-delay-seconds=86400",
        "prism.health.scheduler-interval-seconds=86400",
        // 10202026 the study-arrival relay: the digest of the token "e2e-relay-token", and a short job cycle so a test need not wait long
        "prism.intake.relay.token-sha256=9f8dec313ec390db3b6e56179a163486529a0c7a650a9f5f43d5ab89c1900016",
        "prism.intake.relay.job-seconds=5",
        "logging.level.root=WARN"
})
@Import(E2eSecurityConfiguration.class)
public abstract class AbstractBrowserTest {

    private static final String ADMIN_URL = System.getenv("PRISM_TEST_PG_ADMIN_URL");
    private static final String USER = System.getenv("PRISM_TEST_PG_USER");
    private static final String PASSWORD = System.getenv().getOrDefault("PRISM_TEST_PG_PASSWORD", "");

    private static String database;
    private static HttpServer oidcStub;

    private static Playwright playwright;
    private static Browser browser;

    @LocalServerPort
    protected int port;

    @Autowired
    protected JdbcTemplate jdbc;

    @Autowired
    protected CaseRecordRepository caseRepository;

    /** No email leaves the machine; tests read what would have been sent. */
    @MockitoBean
    protected EmailService emailService;

    private final List<BrowserContext> contexts = new ArrayList<>();
    private final List<Page> pages = new ArrayList<>();

    /** When a test fails, every open page is saved to target/e2e-screenshots so the failure can be seen, not guessed. */
    @RegisterExtension
    final AfterTestExecutionCallback screenshotOnFailure = (ExtensionContext context) -> {
        if (context.getExecutionException().isPresent()) {
            int n = 0;

            for (Page page : pages) {
                try {
                    shot(page, "FAILED-" + context.getRequiredTestClass().getSimpleName() + "-" + context.getRequiredTestMethod().getName() + "-" + (n++));
                } catch (RuntimeException ignored) {
                    // the page may already be closed
                }
            }
        }
    };

    @DynamicPropertySource
    static void environment(DynamicPropertyRegistry registry) throws Exception {
        database = "prism_e2e_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);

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

        Path storage = Files.createTempDirectory("prism-e2e-storage");

        registry.add("spring.datasource.url", () -> url);
        registry.add("spring.datasource.username", () -> USER);
        registry.add("spring.security.oauth2.client.provider.keycloak.issuer-uri", () -> issuer);
        registry.add("prism.files.storage-path", storage::toString);
    }

    @BeforeAll
    static void startBrowser() {
        playwright = Playwright.create();

        // The installed Edge is used so that no browser has to be downloaded.
        browser = playwright.chromium().launch(new BrowserType.LaunchOptions().setChannel("msedge").setHeadless(true));
    }

    @AfterAll
    static void stopBrowser() throws Exception {
        if (browser != null) {
            browser.close();
        }

        if (playwright != null) {
            playwright.close();
        }
        // The database and the OIDC stub are left for the JVM exit hook below: the Spring context is cached across
        // test classes and still needs them while later classes run.
    }

    static {
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try {
                if (oidcStub != null) {
                    oidcStub.stop(0);
                }

                if (database != null) {
                    try (Connection c = DriverManager.getConnection(ADMIN_URL, USER, PASSWORD);
                         Statement s = c.createStatement()) {
                        s.execute("DROP DATABASE IF EXISTS \"" + database + "\" WITH (FORCE)");
                    }
                }
            } catch (Exception ignored) {
                // best effort: a leftover scratch database is harmless
            }
        }));
    }

    @AfterEach
    void closeContexts() {
        contexts.forEach(BrowserContext::close);
        contexts.clear();
        pages.clear();
    }

    // ------------------------------------------------------------------ helpers for tests

    protected String url(String path) {
        return "http://127.0.0.1:" + port + (path.startsWith("/") ? path : "/" + path);
    }

    /** A fresh browser session (no shared cookies) signed in as one of the synthetic users in E2eSecurityConfiguration. */
    protected Page loginAs(String username) {
        BrowserContext context = browser.newContext(new Browser.NewContextOptions().setViewportSize(1440, 900));
        context.setDefaultTimeout(60_000);
        contexts.add(context);

        Page page = context.newPage();
        pages.add(page);
        page.navigate(url("/"));
        page.waitForURL(Pattern.compile(".*/e2e-login.*"));
        page.fill("#username", username);
        page.fill("#password", E2eSecurityConfiguration.PASSWORD);
        page.click("#signin");
        page.waitForURL(url("/") + "**");

        return page;
    }

    /** A synthetic, obviously fake case. The suffix keeps names unique so tests do not collide in the shared database. */
    protected CaseRecordEntity seedCase(String suffix, PatientStatus status) {
        CaseRecordEntity record = SyntheticData.adultCase(suffix);
        record.setPatientStatus(status);
        record.setSiteName("E2E Site");
        return caseRepository.save(record);
    }

    protected void shot(Page page, String name) {
        page.screenshot(new Page.ScreenshotOptions()
                .setPath(Path.of("target", "e2e-screenshots", name + ".png"))
                .setFullPage(true));
    }

    protected Page anonymousPage() {
        BrowserContext context = browser.newContext();
        context.setDefaultTimeout(60_000);
        contexts.add(context);

        Page page = context.newPage();
        pages.add(page);

        return page;
    }
}
