package com.bms.processing.service.health;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.HealthKind;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.service.DicomService;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.discovery.StudyDiscoveryService;
import com.bms.processing.service.discovery.StudyDiscoveryService.ProbeResult;
import com.bms.processing.entity.HealthComponentEntity;
import jakarta.mail.MessagingException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;

/**
 * The checks that contact another system: the identity provider, the archives, DICOM peers and the mail server. They are
 * read-only (a discovery document, a study query, a C-ECHO, an SMTP login that sends nothing) and start disabled. Messages
 * are fixed sentences: a URL, a response body or a credential never appears in them.
 */
final class ExternalHealthChecks {

    private ExternalHealthChecks() {
    }

    static long idOf(HealthComponentEntity component, String prefix) {
        try {
            return Long.parseLong(component.getComponentKey().substring(prefix.length()));
        } catch (RuntimeException ex) {
            return -1;
        }
    }

    // ------------------------------------------------------------------ Keycloak

    @Component
    static class Keycloak implements HealthCheck {
        static final int MAX_BYTES = 64 * 1024;

        private final Environment environment;

        Keycloak(Environment environment) {
            this.environment = environment;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.KEYCLOAK;
        }

        @Override
        public Outcome check(HealthComponentEntity component) throws InterruptedException {
            String issuer = environment.getProperty("spring.security.oauth2.client.provider.keycloak.issuer-uri");

            if (issuer == null || issuer.isBlank()) {
                return Outcome.unknown("No identity provider address is configured.");
            }

            String base = issuer.trim();

            while (base.endsWith("/")) {
                base = base.substring(0, base.length() - 1);
            }

            HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).followRedirects(HttpClient.Redirect.NEVER).build();
            HttpRequest request = HttpRequest.newBuilder(URI.create(base + "/.well-known/openid-configuration"))
                    .timeout(Duration.ofSeconds(5)).header("Accept", "application/json").GET().build();

            try {
                HttpResponse<InputStream> response = client.send(request, HttpResponse.BodyHandlers.ofInputStream());

                try (InputStream body = response.body()) {
                    int status = response.statusCode();

                    if (status >= 500) {
                        return Outcome.down("The identity provider is reporting an error (HTTP " + status + ").");
                    }

                    if (status != 200) {
                        return Outcome.degraded("The identity provider answered HTTP " + status + " for its discovery document.");
                    }

                    String text = new String(body.readNBytes(MAX_BYTES), StandardCharsets.UTF_8);

                    return text.contains("\"issuer\"") && text.contains("\"jwks_uri\"")
                            ? Outcome.healthy("Publishes its discovery document.")
                            : Outcome.degraded("The identity provider answered, but not like an OpenID provider.");
                }
            } catch (HttpTimeoutException ex) {
                return Outcome.down("The identity provider did not answer in time.");
            } catch (IOException ex) {
                return Outcome.down("The identity provider could not be reached.");
            }
        }
    }

    // ------------------------------------------------------------------ archives

    @Component
    static class DiscoveryEndpoint implements HealthCheck {
        private final DicomDiscoveryEndpointRepository endpoints;
        private final StudyDiscoveryService discovery;

        DiscoveryEndpoint(DicomDiscoveryEndpointRepository endpoints, StudyDiscoveryService discovery) {
            this.endpoints = endpoints;
            this.discovery = discovery;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.DISCOVERY_ENDPOINT;
        }

        @Override
        public Outcome check(HealthComponentEntity component) {
            Optional<DicomDiscoveryEndpointEntity> endpoint = endpoints.findById(idOf(component, "endpoint:"));

            if (endpoint.isEmpty()) {
                return Outcome.unknown("The archive is no longer configured.");
            }

            ProbeResult result = discovery.probe(endpoint.get());

            // the probe's text is built from fixed messages (see DiscoveryException) and is safe to keep
            return result.success()
                    ? Outcome.healthy("Answers study queries.")
                    : Outcome.down(result.detail().length() > 250 ? result.detail().substring(0, 250) : result.detail());
        }
    }

    // ------------------------------------------------------------------ DICOM peers

    @Component
    static class DicomEcho implements HealthCheck {
        private final DicomConfigRepository configs;
        private final DicomService dicomService;

        DicomEcho(DicomConfigRepository configs, DicomService dicomService) {
            this.configs = configs;
            this.dicomService = dicomService;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.DICOM_ECHO;
        }

        @Override
        public Outcome check(HealthComponentEntity component) {
            Optional<DicomConfigEntity> config = configs.findById(idOf(component, "echo:"));

            if (config.isEmpty()) {
                return Outcome.unknown("The DICOM configuration no longer exists.");
            }

            boolean answered = SystemSecurity.run(() -> dicomService.testEcho(config.get()));

            return answered ? Outcome.healthy("Answers C-ECHO.") : Outcome.down("The peer did not answer a C-ECHO.");
        }
    }

    // ------------------------------------------------------------------ mail server

    @Component
    static class Smtp implements HealthCheck {
        private final JavaMailSender sender;
        private final String password;

        Smtp(JavaMailSender sender, @Value("${spring.mail.password:}") String password) {
            this.sender = sender;
            this.password = password;
        }

        @Override
        public HealthKind kind() {
            return HealthKind.SMTP;
        }

        @Override
        public Outcome check(HealthComponentEntity component) {
            if (password == null || password.isBlank()) {
                return Outcome.unknown("No mail credentials are configured, so the mail server is not tested.");
            }

            if (!(sender instanceof JavaMailSenderImpl impl)) {
                return Outcome.unknown("This mail sender cannot be tested without sending.");
            }

            try {
                impl.testConnection(); // connects and logs in, sends nothing
                return Outcome.healthy("Accepts connections and the login.");
            } catch (MessagingException ex) {
                return Outcome.down("The mail server could not be reached or rejected the login.");
            }
        }
    }
}
