package com.bms.processing.keycloak;

import com.bms.processing.keycloak.KeycloakAdminException.Kind;
import com.bms.processing.keycloak.KeycloakModels.KeycloakRole;
import com.bms.processing.keycloak.KeycloakModels.NewUser;
import com.bms.processing.support.MutableClock;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the real HTTP client against a local stub that mimics the Keycloak endpoints Prism uses. */
class RestKeycloakAdminClientTest {

    private static final String SECRET = "super-secret-value";

    private HttpServer server;
    private final List<Recorded> requests = new CopyOnWriteArrayList<>();
    private final AtomicInteger tokenIssued = new AtomicInteger();
    private volatile Consumer<HttpExchange> adminHandler = exchange -> respond(exchange, 200, "[]");
    private final MutableClock clock = new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));

    record Recorded(String method, String path, String query, String auth, String body) {
    }

    @BeforeEach
    void start() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);

        server.createContext("/realms/prism/protocol/openid-connect/token", exchange -> {
            requests.add(record(exchange));
            respond(exchange, 200, "{\"access_token\":\"tok-" + tokenIssued.incrementAndGet() + "\",\"expires_in\":60}");
        });

        server.createContext("/admin/realms/prism", exchange -> {
            requests.add(record(exchange));
            adminHandler.accept(exchange);
        });

        server.start();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    private RestKeycloakAdminClient client(String secret) {
        return new RestKeycloakAdminClient(
                "http://127.0.0.1:" + server.getAddress().getPort(), "prism", "prism-dashboard-admin", secret, clock);
    }

    @Test
    void withoutCredentialsNothingIsSentAndTheFailureIsExplicit() {
        var client = client("");

        assertFalse(client.isConfigured());
        var ex = assertThrows(KeycloakAdminException.class, () -> client.searchUsers("a", 0, 10));
        assertEquals(Kind.NOT_CONFIGURED, ex.getKind());
        assertTrue(requests.isEmpty());
    }

    @Test
    void usesClientCredentialsAndSendsTheBearerTokenOnlyToAdminEndpoints() {
        adminHandler = exchange -> respond(exchange, 200, "[{\"id\":\"u1\",\"username\":\"alice\",\"enabled\":true,\"unknownField\":1}]");

        var users = client(SECRET).searchUsers("ali ce", 0, 25);

        assertEquals("alice", users.get(0).username());

        Recorded token = requests.get(0);
        assertEquals("POST", token.method());
        assertTrue(token.body().contains("grant_type=client_credentials"));
        assertTrue(token.body().contains("client_id=prism-dashboard-admin"));
        assertEquals(null, token.auth(), "the token request itself is not authenticated");

        Recorded search = requests.get(1);
        assertEquals("Bearer tok-1", search.auth());
        assertTrue(search.path().endsWith("/users"));
        assertTrue(search.query().contains("search=ali%20ce"), "search text must be URL-encoded: " + search.query());
    }

    @Test
    void tokensAreCachedUntilTheyAreAboutToExpireThenRefreshed() {
        var client = client(SECRET);

        client.listRealmRoles();
        client.listRealmRoles();
        assertEquals(1, tokenIssued.get(), "second call reuses the cached token");

        clock.advance(Duration.ofSeconds(45)); // lifetime 60s minus 30s safety margin has passed
        client.listRealmRoles();
        assertEquals(2, tokenIssued.get());
    }

    @Test
    void anExpiredTokenRejectedByKeycloakIsRefreshedOnceAndTheCallRetried() {
        AtomicInteger attempts = new AtomicInteger();
        adminHandler = exchange -> {
            if (attempts.incrementAndGet() == 1) {
                respond(exchange, 401, "{\"error\":\"invalid_token\"}");
            } else {
                respond(exchange, 200, "[]");
            }
        };

        assertTrue(client(SECRET).listRealmRoles().isEmpty());
        assertEquals(2, tokenIssued.get());
    }

    @Test
    void httpFailuresBecomeSanitizedExceptions() {
        var client = client(SECRET);

        adminHandler = exchange -> respond(exchange, 403, "{\"error\":\"forbidden\",\"detail\":\"" + SECRET + "\"}");
        var forbidden = assertThrows(KeycloakAdminException.class, () -> client.listRealmRoles());
        assertEquals(Kind.FORBIDDEN, forbidden.getKind());

        adminHandler = exchange -> respond(exchange, 409, "{}");
        var conflict = assertThrows(KeycloakAdminException.class,
                () -> client.createUser(new NewUser("alice", "a@example.test", "A", "B"), false));
        assertEquals(Kind.CONFLICT, conflict.getKind());

        adminHandler = exchange -> respond(exchange, 404, "{}");
        assertEquals(Kind.NOT_FOUND, assertThrows(KeycloakAdminException.class, () -> client.getUser("x")).getKind());

        adminHandler = exchange -> respond(exchange, 500, "boom " + SECRET);
        var other = assertThrows(KeycloakAdminException.class, () -> client.getUser("x"));
        assertEquals(Kind.OTHER, other.getKind());

        for (var ex : List.of(forbidden, conflict, other)) {
            assertFalse(String.valueOf(ex.getMessage()).contains(SECRET), "response bodies must not leak into messages");
            assertFalse(String.valueOf(ex.getMessage()).contains("tok-"), "tokens must not leak into messages");
        }
    }

    @Test
    void anUnreachableServerIsReportedAsSuch() {
        var client = client(SECRET);
        server.stop(0);

        var ex = assertThrows(KeycloakAdminException.class, () -> client.listRealmRoles());
        assertEquals(Kind.UNREACHABLE, ex.getKind());
    }

    @Test
    void createUserReturnsTheIdFromTheLocationHeaderAndNeverSendsAPassword() {
        adminHandler = exchange -> {
            exchange.getResponseHeaders().add("Location", "http://kc/admin/realms/prism/users/new-id-123");
            respond(exchange, 201, "");
        };

        String id = client(SECRET).createUser(
                new NewUser("alice", "alice@example.test", "Alice", "Tester"), false);

        assertEquals("new-id-123", id);

        Recorded create = requests.get(requests.size() - 1);
        assertEquals("POST", create.method());
        assertTrue(create.body().contains("\"username\":\"alice\""));
        assertFalse(create.body().toLowerCase().contains("password\":"), "no credential representation is ever sent");
    }

    @Test
    void aNewAccountCarriesNoRequiredActionsAndItsEmailIsNotVerifiedUnlessTheCallerSaysSo() {
        adminHandler = exchange -> {
            exchange.getResponseHeaders().add("Location", "http://kc/admin/realms/prism/users/new-id-1");
            respond(exchange, 201, "");
        };

        var client = client(SECRET);
        client.createUser(new NewUser("alice", "alice@example.test", "Alice", "Tester"), false);

        Recorded plain = requests.get(requests.size() - 1);
        assertFalse(plain.body().contains("requiredActions"), "nothing email-dependent may be put on the account: " + plain.body());
        assertTrue(plain.body().contains("\"emailVerified\":false"));

        client.createUser(new NewUser("bob", "bob@example.test", "Bob", "Tester"), true);

        assertTrue(requests.get(requests.size() - 1).body().contains("\"emailVerified\":true"));
    }

    @Test
    void requiredActionsAreSetByReadModifyWriteInTheirOwnCall() {
        adminHandler = exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                respond(exchange, 200, "{\"id\":\"u1\",\"username\":\"alice\",\"enabled\":true,\"attributes\":{\"dept\":[\"imaging\"]}}");
            } else {
                respond(exchange, 204, "");
            }
        };

        client(SECRET).setUserRequiredActions("u1", Set.of("UPDATE_PASSWORD"));

        Recorded put = requests.get(requests.size() - 1);
        assertEquals("PUT", put.method());
        assertTrue(put.body().contains("\"requiredActions\":[\"UPDATE_PASSWORD\"]"));
        assertTrue(put.body().contains("imaging"), "attributes not touched by Prism must be preserved");
    }

    @Test
    void findingAUserByUsernameIsExactAndCaseInsensitive() {
        adminHandler = exchange -> respond(exchange, 200,
                "[{\"id\":\"u1\",\"username\":\"joanne\"},{\"id\":\"u2\",\"username\":\"Ann\"}]");

        var found = client(SECRET).findUserByUsername("ann");

        assertEquals("u2", found.orElseThrow().id(), "a substring match ('joanne') must never count as the same account");
        assertTrue(requests.get(requests.size() - 1).query().contains("exact=true"));
        assertTrue(client(SECRET).findUserByUsername("nobody").isEmpty());
    }

    @Test
    void aMailServerFailureOnTheActionsEmailIsDistinctFromEveryOtherFailure() {
        var client = client(SECRET);

        adminHandler = exchange -> respond(exchange, 500, "{\"errorMessage\":\"Failed to send execute actions email: smtp " + SECRET + "\"}");
        var smtp = assertThrows(KeycloakAdminException.class, () -> client.sendActionsEmail("u1", List.of("UPDATE_PASSWORD"), 3600));
        assertEquals(Kind.EMAIL_DELIVERY, smtp.getKind());
        assertFalse(smtp.getMessage().contains(SECRET), "Keycloak's own error text must not reach the screen");

        adminHandler = exchange -> respond(exchange, 400, "{\"errorMessage\":\"User email missing\"}");
        assertEquals(Kind.INVALID, assertThrows(KeycloakAdminException.class,
                () -> client.sendActionsEmail("u1", List.of("UPDATE_PASSWORD"), 3600)).getKind());

        adminHandler = exchange -> respond(exchange, 404, "{}");
        assertEquals(Kind.NOT_FOUND, assertThrows(KeycloakAdminException.class,
                () -> client.sendActionsEmail("u1", List.of("UPDATE_PASSWORD"), 3600)).getKind());
    }

    @Test
    void enablingAndDisablingUsesReadModifyWriteSoOtherAttributesSurvive() {
        adminHandler = exchange -> {
            if ("GET".equals(exchange.getRequestMethod())) {
                respond(exchange, 200, "{\"id\":\"u1\",\"username\":\"alice\",\"enabled\":true,\"attributes\":{\"dept\":[\"imaging\"]}}");
            } else {
                respond(exchange, 204, "");
            }
        };

        client(SECRET).setUserEnabled("u1", false);

        Recorded put = requests.get(requests.size() - 1);
        assertEquals("PUT", put.method());
        assertTrue(put.body().contains("\"enabled\":false"));
        assertTrue(put.body().contains("imaging"), "attributes not touched by Prism must be preserved");
    }

    @Test
    void roleAndGroupMembershipChangesUseTheSupportedEndpoints() {
        var client = client(SECRET);
        adminHandler = exchange -> respond(exchange, 204, "");

        client.addUserRealmRoles("u1", List.of(new KeycloakRole("r1", "USER")));
        client.removeUserRealmRoles("u1", List.of(new KeycloakRole("r1", "USER")));
        client.addUserToGroup("u1", "g1");
        client.removeUserFromGroup("u1", "g1");
        client.sendActionsEmail("u1", List.of("UPDATE_PASSWORD"), 3600);

        List<String> calls = new ArrayList<>();
        requests.stream().filter(r -> r.path().startsWith("/admin"))
                .forEach(r -> calls.add(r.method() + " " + r.path().replace("/admin/realms/prism", "")));

        assertEquals(List.of(
                "POST /users/u1/role-mappings/realm",
                "DELETE /users/u1/role-mappings/realm",
                "PUT /users/u1/groups/g1",
                "DELETE /users/u1/groups/g1",
                "PUT /users/u1/execute-actions-email"
        ), calls);

        Recorded delete = requests.stream().filter(r -> r.method().equals("DELETE")).findFirst().orElseThrow();
        assertTrue(delete.body().contains("\"name\":\"USER\""), "DELETE carries the roles to remove in its body");
        assertTrue(requests.get(requests.size() - 1).query().contains("lifespan=3600"));
    }

    @Test
    void nestedGroupsAreFlattenedWithTheirPaths() {
        adminHandler = exchange -> respond(exchange, 200,
                "[{\"id\":\"g1\",\"name\":\"Orgs\",\"path\":\"/Orgs\",\"subGroups\":[{\"id\":\"g2\",\"name\":\"BMS\",\"path\":\"/Orgs/BMS\",\"subGroups\":[]}]}]");

        var groups = client(SECRET).listGroups();

        assertEquals(List.of("/Orgs", "/Orgs/BMS"), groups.stream().map(g -> g.path()).toList());
    }

    // ------------------------------------------------------------ credential reset (temporary passwords)

    private static final String PASSWORD = "Tmp-Pass-7391";

    @Test
    void aTemporaryPasswordGoesToKeycloaksCredentialResetAsATemporaryPasswordCredential() {
        adminHandler = exchange -> respond(exchange, 204, "");

        client(SECRET).resetPassword("u1", PASSWORD, true);

        Recorded put = requests.get(requests.size() - 1);
        assertEquals("PUT", put.method());
        assertEquals("/admin/realms/prism/users/u1/reset-password", put.path());
        assertEquals("Bearer tok-1", put.auth());
        assertTrue(put.body().contains("\"type\":\"password\""), put.body());
        assertTrue(put.body().contains("\"value\":\"" + PASSWORD + "\""), "the password reaches Keycloak");
        assertTrue(put.body().contains("\"temporary\":true"), "Keycloak is told to require a change at next sign-in");
        assertEquals(1, requests.stream().filter(r -> r.path().endsWith("/reset-password")).count());
    }

    @Test
    void aPasswordKeycloaksPolicyRefusesIsReportedWithItsReasonAndNeverTheEcho() {
        var client = client(SECRET);

        adminHandler = exchange -> respond(exchange, 400, "{\"error\":\"HTTP 400 Bad Request\",\"errorMessage\":\"Invalid password: minimum length 12.\"}");
        var policy = assertThrows(KeycloakAdminException.class, () -> client.resetPassword("u1", PASSWORD, true));
        assertEquals(Kind.PASSWORD_POLICY, policy.getKind());
        assertTrue(policy.getMessage().contains("minimum length 12"), policy.getMessage());

        // a response that repeats what was sent is not shown
        adminHandler = exchange -> respond(exchange, 400, "{\"errorMessage\":\"Invalid password: " + PASSWORD + " is not allowed\"}");
        var echo = assertThrows(KeycloakAdminException.class, () -> client.resetPassword("u1", PASSWORD, true));
        assertEquals(Kind.PASSWORD_POLICY, echo.getKind());
        assertFalse(echo.getMessage().contains(PASSWORD));

        // nothing to read: a generic sentence
        adminHandler = exchange -> respond(exchange, 400, "{}");
        assertTrue(assertThrows(KeycloakAdminException.class, () -> client.resetPassword("u1", PASSWORD, true)).getMessage()
                .contains("password policy"));

        adminHandler = exchange -> respond(exchange, 403, "{}");
        assertEquals(Kind.FORBIDDEN, assertThrows(KeycloakAdminException.class, () -> client.resetPassword("u1", PASSWORD, true)).getKind());

        adminHandler = exchange -> respond(exchange, 404, "{}");
        assertEquals(Kind.NOT_FOUND, assertThrows(KeycloakAdminException.class, () -> client.resetPassword("u1", PASSWORD, true)).getKind());

        for (var ex : List.of(policy, echo)) {
            assertFalse(String.valueOf(ex.getMessage()).contains(SECRET));
            assertFalse(String.valueOf(ex.getMessage()).contains("tok-"));
        }
    }

    @Test
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    void thePasswordIsNeverWrittenToTheLogWhateverKeycloakAnswers(org.springframework.boot.test.system.CapturedOutput output) {
        var client = client(SECRET);

        adminHandler = exchange -> respond(exchange, 204, "");
        client.resetPassword("u1", PASSWORD, true);

        for (int status : new int[] {400, 401, 403, 404, 500}) {
            adminHandler = exchange -> respond(exchange, status, "{\"errorMessage\":\"nope\"}");
            assertThrows(KeycloakAdminException.class, () -> client.resetPassword("u1", PASSWORD, true));
        }

        assertFalse(output.getAll().contains(PASSWORD), "the password must not appear in any log line");
    }

    @Test
    void withoutCredentialsNoPasswordRequestIsSent() {
        var client = client("");

        assertEquals(Kind.NOT_CONFIGURED, assertThrows(KeycloakAdminException.class, () -> client.resetPassword("u1", PASSWORD, true)).getKind());
        assertTrue(requests.isEmpty());
    }

    // ------------------------------------------------------------ stub helpers

    private static Recorded record(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        return new Recorded(
                exchange.getRequestMethod(),
                exchange.getRequestURI().getRawPath(),
                exchange.getRequestURI().getRawQuery() == null ? "" : exchange.getRequestURI().getRawQuery(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                body
        );
    }

    private static void respond(HttpExchange exchange, int status, String body) {
        try {
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(status, status == 204 || bytes.length == 0 ? -1 : bytes.length);
            if (bytes.length > 0 && status != 204) {
                exchange.getResponseBody().write(bytes);
            }
            exchange.close();
        } catch (IOException e) {
            throw new RuntimeException(e);
        }
    }
}
