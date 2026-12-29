package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.QidoAuthType;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import org.springframework.core.env.Environment;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/**
 * The HTTP side of every DICOMweb query this application makes (study and series listings). One place keeps the
 * properties that matter for an archive in production the same everywhere:
 * <ul>
 *   <li>GET only; redirects are never followed, so a credential cannot be forwarded to another host.</li>
 *   <li>The response size is bounded.</li>
 *   <li>Failures become {@link DiscoveryException}s with fixed messages; URLs, bodies and credentials never leave here.</li>
 *   <li>Credentials are read from the server environment variable the endpoint names, never stored.</li>
 * </ul>
 */
final class QidoTransport {

    static final int MAX_RESPONSE_BYTES = 16 * 1024 * 1024;

    private final Environment environment;

    QidoTransport(Environment environment) {
        this.environment = environment;
    }

    HttpClient client(DicomDiscoveryEndpointEntity endpoint) {
        return HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(Math.min(10, endpoint.getRequestTimeoutSeconds())))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
    }

    String baseUrl(DicomDiscoveryEndpointEntity endpoint) throws DiscoveryException {
        if (endpoint.getQidoBaseUrl() == null || endpoint.getQidoBaseUrl().isBlank()) {
            throw new DiscoveryException(Kind.CONFIGURATION, "No DICOMweb base URL is configured.");
        }

        String base = endpoint.getQidoBaseUrl().trim();

        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }

        return base;
    }

    String authorizationHeader(DicomDiscoveryEndpointEntity endpoint) throws DiscoveryException {
        QidoAuthType type = endpoint.getQidoAuthType() == null ? QidoAuthType.NONE : endpoint.getQidoAuthType();

        if (type == QidoAuthType.NONE) {
            return null;
        }

        String variable = endpoint.getQidoCredentialEnv();

        if (variable == null || !variable.startsWith(DiscoveryEndpointValidator.CREDENTIAL_PREFIX)) {
            throw new DiscoveryException(Kind.CONFIGURATION, "The credential variable is not configured correctly.");
        }

        String secret = environment.getProperty(variable);

        if (secret == null || secret.isBlank()) {
            throw new DiscoveryException(Kind.CONFIGURATION, "The credential variable is empty or not set on the server.");
        }

        return type == QidoAuthType.BEARER
                ? "Bearer " + secret.trim()
                : "Basic " + Base64.getEncoder().encodeToString(secret.trim().getBytes(StandardCharsets.UTF_8));
    }

    /** @return the response body, or an empty array for HTTP 204 (no matches) */
    byte[] get(HttpClient client, DicomDiscoveryEndpointEntity endpoint, String authorization, URI uri, String what)
            throws DiscoveryException {
        HttpRequest.Builder request = HttpRequest.newBuilder(uri)
                .timeout(Duration.ofSeconds(endpoint.getRequestTimeoutSeconds()))
                .header("Accept", "application/dicom+json")
                .GET();

        if (authorization != null) {
            request.header("Authorization", authorization);
        }

        HttpResponse<InputStream> response;

        try {
            response = client.send(request.build(), HttpResponse.BodyHandlers.ofInputStream());
        } catch (HttpTimeoutException ex) {
            throw new DiscoveryException(Kind.TIMEOUT, "The DICOMweb service did not answer in time.", ex);
        } catch (IOException ex) {
            throw new DiscoveryException(Kind.UNREACHABLE, "The DICOMweb service could not be reached.", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DiscoveryException(Kind.UNREACHABLE, "The request was interrupted.", ex);
        }

        try (InputStream body = response.body()) {
            int status = response.statusCode();

            if (status == 204) {
                return new byte[0];
            }

            if (status == 401 || status == 403) {
                throw new DiscoveryException(Kind.AUTH, "The DICOMweb service rejected the credentials (HTTP " + status + ").");
            }

            if (status == 404 || status == 405 || status == 501) {
                throw new DiscoveryException(Kind.UNSUPPORTED, "The service does not offer QIDO-RS " + what + " queries (HTTP " + status + ").");
            }

            if (status < 200 || status >= 300) {
                throw new DiscoveryException(Kind.UNAVAILABLE, "The DICOMweb service returned HTTP " + status + ".");
            }

            byte[] bytes = body.readNBytes(MAX_RESPONSE_BYTES + 1);

            if (bytes.length > MAX_RESPONSE_BYTES) {
                throw new DiscoveryException(Kind.PROTOCOL, "The DICOMweb response is too large.");
            }

            return bytes;
        } catch (IOException ex) {
            throw new DiscoveryException(Kind.UNREACHABLE, "The DICOMweb response could not be read.", ex);
        }
    }
}
