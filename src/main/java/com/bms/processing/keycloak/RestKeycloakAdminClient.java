package com.bms.processing.keycloak;

import com.bms.processing.keycloak.KeycloakAdminException.Kind;
import com.bms.processing.keycloak.KeycloakModels.KeycloakGroup;
import com.bms.processing.keycloak.KeycloakModels.KeycloakRole;
import com.bms.processing.keycloak.KeycloakModels.KeycloakUser;
import com.bms.processing.keycloak.KeycloakModels.NewUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.net.URI;
import java.net.http.HttpClient;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Keycloak Admin REST API client authenticated with a service account (client-credentials grant).
 *
 * The access token lives only in this object. It is never logged, returned, or sent to a browser,
 * and error messages are generic. Nothing here touches Keycloak's database.
 */
@Component
public class RestKeycloakAdminClient implements KeycloakAdminClient {

    private static final Logger log = LoggerFactory.getLogger(RestKeycloakAdminClient.class);

    private static final int GROUP_PAGE_SIZE = 500;
    private static final int ROLE_PAGE_SIZE = 500;

    private final String adminBase;
    private final String tokenUrl;
    private final String clientId;
    private final String clientSecret;
    private final RestClient http;
    private final Clock clock;

    private String accessToken;
    private Instant tokenExpiry = Instant.EPOCH;

    public RestKeycloakAdminClient(
            @Value("${prism.keycloak.admin.base-url:http://localhost:8843}") String baseUrl,
            @Value("${prism.keycloak.admin.realm:prism}") String realm,
            @Value("${prism.keycloak.admin.client-id:prism-dashboard-admin}") String clientId,
            @Value("${prism.keycloak.admin.client-secret:}") String clientSecret,
            Clock clock
    ) {
        String base = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;

        this.adminBase = base + "/admin/realms/" + realm;
        this.tokenUrl = base + "/realms/" + realm + "/protocol/openid-connect/token";
        this.clientId = clientId;
        this.clientSecret = clientSecret == null ? "" : clientSecret;
        this.clock = clock;

        var requestFactory = new JdkClientHttpRequestFactory(
                HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()
        );
        requestFactory.setReadTimeout(Duration.ofSeconds(10));

        // Every admin call carries the service-account token; the token request itself must not.
        this.http = RestClient.builder()
                .requestFactory(requestFactory)
                .requestInterceptor((request, body, execution) -> {
                    if (!request.getURI().toString().equals(tokenUrl)) {
                        request.getHeaders().set(HttpHeaders.AUTHORIZATION, "Bearer " + token());
                    }
                    return execution.execute(request, body);
                })
                .build();
    }

    @Override
    public boolean isConfigured() {
        return !clientSecret.isBlank();
    }

    // ------------------------------------------------------------------ users

    @Override
    public List<KeycloakUser> searchUsers(String search, int first, int max) {
        return call(() -> get(
                "/users?search={s}&first={f}&max={m}&briefRepresentation=true",
                new ParameterizedTypeReference<List<KeycloakUser>>() {
                },
                search == null ? "" : search, first, max
        ));
    }

    @Override
    public KeycloakUser getUser(String userId) {
        return call(() -> get("/users/{id}", new ParameterizedTypeReference<KeycloakUser>() {
        }, userId));
    }

    @Override
    public java.util.Optional<KeycloakUser> findUserByUsername(String username) {
        // exact=true: without it Keycloak matches substrings, and "ann" would find "joanne"
        List<KeycloakUser> found = call(() -> get(
                "/users?username={u}&exact=true&briefRepresentation=true",
                new ParameterizedTypeReference<List<KeycloakUser>>() {
                },
                username == null ? "" : username
        ));

        return found == null
                ? java.util.Optional.empty()
                : found.stream().filter(u -> username != null && username.equalsIgnoreCase(u.username())).findFirst();
    }

    @Override
    public String createUser(NewUser user, boolean emailVerified) {
        // 10192026 no requiredActions here on purpose: the account starts with nothing email-dependent on it. Anything the
        // onboarding policy asks for is a separate, separately reported call (setUserRequiredActions).
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("username", user.username());
        body.put("email", user.email());
        body.put("firstName", user.firstName());
        body.put("lastName", user.lastName());
        body.put("enabled", true);
        body.put("emailVerified", emailVerified);

        return call(() -> {
            var response = http.post()
                    .uri(adminBase + "/users")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .retrieve()
                    .toBodilessEntity();

            URI location = response.getHeaders().getLocation();

            if (location == null || location.getPath() == null) {
                throw new KeycloakAdminException(Kind.OTHER, "Keycloak created the user but did not return its id.");
            }

            String path = location.getPath();
            return path.substring(path.lastIndexOf('/') + 1);
        });
    }

    @Override
    public void setUserRequiredActions(String userId, Set<String> requiredActions) {
        call(() -> {
            // Read-modify-write, as for enabled: a partial representation can reset fields under Keycloak's user profile.
            Map<String, Object> current = get("/users/{id}", new ParameterizedTypeReference<Map<String, Object>>() {
            }, userId);

            current.put("requiredActions", List.copyOf(requiredActions));

            http.put()
                    .uri(adminBase + "/users/{id}", userId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(current)
                    .retrieve()
                    .toBodilessEntity();

            return null;
        });
    }

    @Override
    public void resetPassword(String userId, String password, boolean temporary) {
        call(() -> {
            // Keycloak's credential representation. The value is sent to Keycloak and nowhere else: it is not logged here, not kept
            // in a field, and no message built below includes it.
            Map<String, Object> credential = new LinkedHashMap<>();
            credential.put("type", "password");
            credential.put("value", password);
            credential.put("temporary", temporary);

            try {
                http.put()
                        .uri(adminBase + "/users/{id}/reset-password", userId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(credential)
                        .retrieve()
                        .toBodilessEntity();
            } catch (RestClientResponseException ex) {
                // 400 is Keycloak's answer to a password its policy refuses ("Invalid password: minimum length 8.")
                if (ex.getStatusCode().value() == 400) {
                    log.warn("Keycloak refused a password under the realm policy");
                    throw new KeycloakAdminException(Kind.PASSWORD_POLICY, policyMessage(ex, password), ex);
                }

                throw ex;
            }

            return null;
        });
    }

    private static final Pattern ERROR_MESSAGE = Pattern.compile("\"errorMessage\"\\s*:\\s*\"((?:[^\"\\\\]|\\\\.)*)\"");

    /** Keycloak's own policy text is useful to the administrator; it is shown only if it is short, plain and does not echo the password. */
    private static String policyMessage(RestClientResponseException ex, String password) {
        String generic = "Keycloak rejected the password under the realm's password policy.";
        Matcher m = ERROR_MESSAGE.matcher(ex.getResponseBodyAsString());

        if (!m.find()) {
            return generic;
        }

        String text = m.group(1).replaceAll("\\\\.", " ").replaceAll("[\\p{Cntrl}]", " ").trim();

        if (text.isEmpty() || text.length() > 200 || (password != null && !password.isEmpty() && text.contains(password))) {
            return generic;
        }

        return "Keycloak rejected the password: " + text;
    }

    @Override
    public void setUserEnabled(String userId, boolean enabled) {
        call(() -> {
            // Read-modify-write: sending a partial representation can reset fields under Keycloak's user profile.
            Map<String, Object> current = get("/users/{id}", new ParameterizedTypeReference<Map<String, Object>>() {
            }, userId);

            current.put("enabled", enabled);

            http.put()
                    .uri(adminBase + "/users/{id}", userId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(current)
                    .retrieve()
                    .toBodilessEntity();

            return null;
        });
    }

    // ------------------------------------------------------------------ roles

    @Override
    public List<KeycloakRole> listRealmRoles() {
        return call(() -> get("/roles?first=0&max={m}", new ParameterizedTypeReference<List<KeycloakRole>>() {
        }, ROLE_PAGE_SIZE));
    }

    @Override
    public List<KeycloakRole> getUserRealmRoles(String userId) {
        return call(() -> get("/users/{id}/role-mappings/realm", new ParameterizedTypeReference<List<KeycloakRole>>() {
        }, userId));
    }

    @Override
    public void addUserRealmRoles(String userId, List<KeycloakRole> roles) {
        call(() -> {
            http.post()
                    .uri(adminBase + "/users/{id}/role-mappings/realm", userId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(roles)
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    @Override
    public void removeUserRealmRoles(String userId, List<KeycloakRole> roles) {
        call(() -> {
            http.method(HttpMethod.DELETE)
                    .uri(adminBase + "/users/{id}/role-mappings/realm", userId)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(roles)
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    @Override
    public List<KeycloakUser> listUsersWithRealmRole(String roleName) {
        return call(() -> get("/roles/{role}/users?first=0&max={m}", new ParameterizedTypeReference<List<KeycloakUser>>() {
        }, roleName, ROLE_PAGE_SIZE));
    }

    // ------------------------------------------------------------------ groups

    @Override
    public List<KeycloakGroup> listGroups() {
        return call(() -> {
            List<KeycloakGroup> top = get(
                    "/groups?briefRepresentation=true&first=0&max={m}",
                    new ParameterizedTypeReference<List<KeycloakGroup>>() {
                    },
                    GROUP_PAGE_SIZE
            );

            List<KeycloakGroup> flat = new ArrayList<>();
            flatten(top, flat);
            return flat;
        });
    }

    @Override
    public List<KeycloakGroup> getUserGroups(String userId) {
        return call(() -> get("/users/{id}/groups", new ParameterizedTypeReference<List<KeycloakGroup>>() {
        }, userId));
    }

    @Override
    public void addUserToGroup(String userId, String groupId) {
        call(() -> {
            http.put()
                    .uri(adminBase + "/users/{id}/groups/{gid}", userId, groupId)
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    @Override
    public void removeUserFromGroup(String userId, String groupId) {
        call(() -> {
            http.delete()
                    .uri(adminBase + "/users/{id}/groups/{gid}", userId, groupId)
                    .retrieve()
                    .toBodilessEntity();
            return null;
        });
    }

    // ------------------------------------------------------------------ credentials

    @Override
    public void sendActionsEmail(String userId, List<String> actions, int lifespanSeconds) {
        call(() -> {
            try {
                http.put()
                        .uri(adminBase + "/users/{id}/execute-actions-email?lifespan={l}", userId, lifespanSeconds)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(actions)
                        .retrieve()
                        .toBodilessEntity();
            } catch (RestClientResponseException ex) {
                // Keycloak answers 500 when it accepted the request but its mail server is missing or refused the message
                if (ex.getStatusCode().is5xxServerError()) {
                    log.warn("Keycloak could not send the account email (HTTP {})", ex.getStatusCode().value());
                    throw new KeycloakAdminException(
                            Kind.EMAIL_DELIVERY,
                            "Keycloak could not send the email. Its mail server is not configured or did not accept the message.",
                            ex);
                }

                throw ex;
            }
            return null;
        });
    }

    // ------------------------------------------------------------------ plumbing

    private <T> T get(String path, ParameterizedTypeReference<T> type, Object... uriVariables) {
        return http.get()
                .uri(adminBase + path, uriVariables)
                .retrieve()
                .body(type);
    }

    /** Runs one Admin API operation, refreshing the token once if Keycloak rejects it, and sanitizes failures. */
    private <T> T call(Supplier<T> operation) {
        if (!isConfigured()) {
            throw new KeycloakAdminException(
                    Kind.NOT_CONFIGURED,
                    "User management is not configured. Set the Keycloak admin service-account credentials."
            );
        }

        try {
            try {
                return operation.get();
            } catch (RestClientResponseException ex) {
                if (ex.getStatusCode().value() != 401) {
                    throw ex;
                }

                invalidateToken();
                return operation.get();
            }
        } catch (KeycloakAdminException ex) {
            throw ex;
        } catch (RestClientResponseException ex) {
            throw translate(ex);
        } catch (ResourceAccessException ex) {
            log.warn("Keycloak admin API unreachable: {}", ex.getClass().getSimpleName());
            throw new KeycloakAdminException(
                    Kind.UNREACHABLE,
                    "Keycloak could not be reached. Try again shortly.",
                    ex
            );
        } catch (RuntimeException ex) {
            log.warn("Keycloak admin API call failed: {}", ex.getClass().getSimpleName());
            throw new KeycloakAdminException(Kind.OTHER, "The Keycloak request failed unexpectedly.", ex);
        }
    }

    private KeycloakAdminException translate(RestClientResponseException ex) {
        int status = ex.getStatusCode().value();
        log.warn("Keycloak admin API returned HTTP {}", status);

        return switch (status) {
            case 400 -> new KeycloakAdminException(Kind.INVALID, "Keycloak rejected the request as invalid.", ex);
            case 401, 403 -> new KeycloakAdminException(
                    Kind.FORBIDDEN,
                    "Prism's Keycloak service account is not permitted to do that. "
                            + "Check its realm-management roles.",
                    ex);
            case 404 -> new KeycloakAdminException(Kind.NOT_FOUND, "Keycloak could not find that item.", ex);
            case 409 -> new KeycloakAdminException(
                    Kind.CONFLICT, "A user with that username or email already exists.", ex);
            default -> new KeycloakAdminException(Kind.OTHER, "Keycloak returned an error (HTTP " + status + ").", ex);
        };
    }

    private synchronized String token() {
        if (accessToken != null && clock.instant().isBefore(tokenExpiry.minusSeconds(30))) {
            return accessToken;
        }

        MultiValueMap<String, String> form = new LinkedMultiValueMap<>();
        form.add("grant_type", "client_credentials");
        form.add("client_id", clientId);
        form.add("client_secret", clientSecret);

        Map<String, Object> response = http.post()
                .uri(tokenUrl)
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(new ParameterizedTypeReference<Map<String, Object>>() {
                });

        if (response == null || !(response.get("access_token") instanceof String token)) {
            throw new KeycloakAdminException(Kind.FORBIDDEN, "Keycloak did not issue a service-account token.");
        }

        long expiresIn = response.get("expires_in") instanceof Number number ? number.longValue() : 60;

        accessToken = token;
        tokenExpiry = clock.instant().plusSeconds(expiresIn);

        return accessToken;
    }

    private synchronized void invalidateToken() {
        accessToken = null;
        tokenExpiry = Instant.EPOCH;
    }

    private void flatten(List<KeycloakGroup> groups, List<KeycloakGroup> out) {
        if (groups == null) {
            return;
        }

        for (KeycloakGroup group : groups) {
            out.add(new KeycloakGroup(group.id(), group.name(), group.path(), null));
            flatten(group.subGroups(), out);
        }
    }
}
