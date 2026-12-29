package com.bms.processing.service.health;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.service.DicomService;
import com.bms.processing.service.discovery.StudyDiscoveryService;
import com.bms.processing.service.discovery.StudyDiscoveryService.ProbeResult;
import com.bms.processing.service.health.HealthCheck.Outcome;
import com.bms.processing.support.StubHttpServer;
import com.bms.processing.support.StubHttpServer.Response;
import jakarta.mail.MessagingException;
import org.junit.jupiter.api.Test;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.JavaMailSenderImpl;
import org.springframework.mock.env.MockEnvironment;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The checks that contact another system, against loopback stand-ins and mocks. No real system is contacted. */
class ExternalHealthChecksTest {

    private static HealthComponentEntity component(String key, HealthKind kind) {
        return HealthFixtures.component(key, kind, true, HealthCriticality.IMPORTANT, "External", null);
    }

    // ------------------------------------------------------------ Keycloak

    private static MockEnvironment issuer(StubHttpServer server) {
        MockEnvironment env = new MockEnvironment();
        env.setProperty("spring.security.oauth2.client.provider.keycloak.issuer-uri", server.baseUrl() + "/realms/prism/");

        return env;
    }

    private static final String DISCOVERY = "{\"issuer\":\"x\",\"jwks_uri\":\"y\",\"authorization_endpoint\":\"z\"}";

    @Test
    void keycloakIsHealthyWhenItPublishesItsDiscoveryDocument() throws Exception {
        try (StubHttpServer server = new StubHttpServer()) {
            server.respond(r -> Response.json(DISCOVERY));

            Outcome outcome = new ExternalHealthChecks.Keycloak(issuer(server)).check(component("keycloak", HealthKind.KEYCLOAK));

            assertEquals(HealthStatus.HEALTHY, outcome.status());
            assertEquals("/realms/prism/.well-known/openid-configuration", server.requests().get(0).path());
            assertFalse(outcome.message().contains("127.0.0.1"), "no address in the message");
        }
    }

    @Test
    void keycloakAnsweringSomethingElseIsDegradedAndAServerErrorIsDown() throws Exception {
        try (StubHttpServer server = new StubHttpServer()) {
            ExternalHealthChecks.Keycloak check = new ExternalHealthChecks.Keycloak(issuer(server));

            server.respond(r -> Response.json("{\"hello\":\"world\"}"));
            assertEquals(HealthStatus.DEGRADED, check.check(component("keycloak", HealthKind.KEYCLOAK)).status());

            server.respond(r -> Response.status(404));
            assertEquals(HealthStatus.DEGRADED, check.check(component("keycloak", HealthKind.KEYCLOAK)).status());

            server.respond(r -> Response.status(503));
            Outcome down = check.check(component("keycloak", HealthKind.KEYCLOAK));
            assertEquals(HealthStatus.DOWN, down.status());
            assertTrue(down.message().contains("HTTP 503"));
        }
    }

    @Test
    void keycloakIsNeverFollowedThroughARedirect() throws Exception {
        try (StubHttpServer server = new StubHttpServer(); StubHttpServer elsewhere = new StubHttpServer()) {
            server.respond(r -> Response.redirect(elsewhere.baseUrl() + "/stolen"));

            Outcome outcome = new ExternalHealthChecks.Keycloak(issuer(server)).check(component("keycloak", HealthKind.KEYCLOAK));

            assertEquals(HealthStatus.DEGRADED, outcome.status());
            assertTrue(elsewhere.requests().isEmpty());
        }
    }

    @Test
    void keycloakThatCannotBeReachedIsDown() throws Exception {
        StubHttpServer server = new StubHttpServer();
        MockEnvironment env = issuer(server);
        server.close();

        assertEquals(HealthStatus.DOWN, new ExternalHealthChecks.Keycloak(env).check(component("keycloak", HealthKind.KEYCLOAK)).status());
    }

    @Test
    void anUnconfiguredIdentityProviderIsUnknownNotHealthy() throws Exception {
        assertEquals(HealthStatus.UNKNOWN, new ExternalHealthChecks.Keycloak(new MockEnvironment()).check(component("keycloak", HealthKind.KEYCLOAK)).status());
    }

    // ------------------------------------------------------------ archives

    @Test
    void anArchiveThatAnswersAProbeIsHealthyAndOneThatDoesNotIsDownWithTheProbesSafeText() {
        DicomDiscoveryEndpointRepository repo = mock(DicomDiscoveryEndpointRepository.class);
        StudyDiscoveryService discovery = mock(StudyDiscoveryService.class);
        DicomDiscoveryEndpointEntity endpoint = new DicomDiscoveryEndpointEntity();
        when(repo.findById(12L)).thenReturn(Optional.of(endpoint));
        ExternalHealthChecks.DiscoveryEndpoint check = new ExternalHealthChecks.DiscoveryEndpoint(repo, discovery);

        when(discovery.probe(endpoint)).thenReturn(new ProbeResult(true, "QIDO: reachable."));
        assertEquals(HealthStatus.HEALTHY, check.check(component("endpoint:12", HealthKind.DISCOVERY_ENDPOINT)).status());

        when(discovery.probe(endpoint)).thenReturn(new ProbeResult(false, "QIDO: UNREACHABLE - The DICOMweb service could not be reached."));
        Outcome down = check.check(component("endpoint:12", HealthKind.DISCOVERY_ENDPOINT));

        assertEquals(HealthStatus.DOWN, down.status());
        assertTrue(down.message().contains("could not be reached"));

        when(discovery.probe(endpoint)).thenReturn(new ProbeResult(false, "x".repeat(400)));
        assertEquals(250, check.check(component("endpoint:12", HealthKind.DISCOVERY_ENDPOINT)).message().length());
    }

    @Test
    void anArchiveThatNoLongerExistsIsUnknown() {
        DicomDiscoveryEndpointRepository repo = mock(DicomDiscoveryEndpointRepository.class);
        when(repo.findById(any())).thenReturn(Optional.empty());

        Outcome outcome = new ExternalHealthChecks.DiscoveryEndpoint(repo, mock(StudyDiscoveryService.class))
                .check(component("endpoint:99", HealthKind.DISCOVERY_ENDPOINT));

        assertEquals(HealthStatus.UNKNOWN, outcome.status());
    }

    // ------------------------------------------------------------ DICOM peers

    @Test
    void aDicomPeerIsHealthyWhenItAnswersAnEchoAndDownWhenItDoesNot() {
        DicomConfigRepository configs = mock(DicomConfigRepository.class);
        DicomService dicom = mock(DicomService.class);
        DicomConfigEntity config = new DicomConfigEntity();
        when(configs.findById(3L)).thenReturn(Optional.of(config));
        ExternalHealthChecks.DicomEcho check = new ExternalHealthChecks.DicomEcho(configs, dicom);

        when(dicom.testEcho(config)).thenReturn(true);
        assertEquals(HealthStatus.HEALTHY, check.check(component("echo:3", HealthKind.DICOM_ECHO)).status());

        when(dicom.testEcho(config)).thenReturn(false);
        assertEquals(HealthStatus.DOWN, check.check(component("echo:3", HealthKind.DICOM_ECHO)).status());
    }

    @Test
    void aDicomConfigurationThatNoLongerExistsIsUnknownAndNothingIsContacted() {
        DicomConfigRepository configs = mock(DicomConfigRepository.class);
        DicomService dicom = mock(DicomService.class);
        when(configs.findById(any())).thenReturn(Optional.empty());

        Outcome outcome = new ExternalHealthChecks.DicomEcho(configs, dicom).check(component("echo:3", HealthKind.DICOM_ECHO));

        assertEquals(HealthStatus.UNKNOWN, outcome.status());
        verify(dicom, never()).testEcho(any());
    }

    // ------------------------------------------------------------ mail server

    @Test
    void withoutMailCredentialsTheMailServerIsUnknownAndNotContacted() throws Exception {
        JavaMailSenderImpl sender = mock(JavaMailSenderImpl.class);

        assertEquals(HealthStatus.UNKNOWN, new ExternalHealthChecks.Smtp(sender, "").check(component("smtp", HealthKind.SMTP)).status());
        assertEquals(HealthStatus.UNKNOWN, new ExternalHealthChecks.Smtp(sender, "   ").check(component("smtp", HealthKind.SMTP)).status());
        verify(sender, never()).testConnection();
    }

    @Test
    void aMailServerThatAcceptsTheLoginIsHealthyAndNothingIsSent() throws Exception {
        JavaMailSenderImpl sender = mock(JavaMailSenderImpl.class);

        Outcome outcome = new ExternalHealthChecks.Smtp(sender, "secret").check(component("smtp", HealthKind.SMTP));

        assertEquals(HealthStatus.HEALTHY, outcome.status());
        verify(sender).testConnection();
        verify(sender, never()).send(any(org.springframework.mail.SimpleMailMessage.class));
    }

    @Test
    void aMailServerThatRejectsTheLoginIsDownWithoutRepeatingTheErrorText() throws Exception {
        JavaMailSenderImpl sender = mock(JavaMailSenderImpl.class);
        doThrow(new MessagingException("535 bad credentials for support@example.test at smtp.example.test")).when(sender).testConnection();

        Outcome outcome = new ExternalHealthChecks.Smtp(sender, "secret").check(component("smtp", HealthKind.SMTP));

        assertEquals(HealthStatus.DOWN, outcome.status());
        assertFalse(outcome.message().contains("example.test"));
        assertFalse(outcome.message().contains("535"));
    }

    @Test
    void aMailSenderThatCannotBeTestedWithoutSendingIsUnknown() throws Exception {
        JavaMailSender other = mock(JavaMailSender.class);

        assertEquals(HealthStatus.UNKNOWN, new ExternalHealthChecks.Smtp(other, "secret").check(component("smtp", HealthKind.SMTP)).status());
        verify(other, never()).send(any(org.springframework.mail.SimpleMailMessage.class));
    }

    @Test
    void theIdOfAComponentIsReadFromItsKey() {
        assertEquals(12, ExternalHealthChecks.idOf(component("endpoint:12", HealthKind.DISCOVERY_ENDPOINT), "endpoint:"));
        assertEquals(-1, ExternalHealthChecks.idOf(component("endpoint:abc", HealthKind.DISCOVERY_ENDPOINT), "endpoint:"));
    }
}
