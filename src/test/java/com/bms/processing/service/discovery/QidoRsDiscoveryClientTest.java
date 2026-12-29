package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.QidoAuthType;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import com.bms.processing.service.discovery.StudyDiscoveryClient.StudyListing;
import com.bms.processing.support.StubHttpServer;
import com.bms.processing.support.StubHttpServer.Response;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.time.LocalDate;
import java.util.Base64;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** QIDO-RS client against a loopback HTTP stub with synthetic DICOM JSON. No real archive is contacted. */
class QidoRsDiscoveryClientTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 1);

    private StubHttpServer server;
    private MockEnvironment environment;
    private QidoRsDiscoveryClient client;
    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() throws Exception {
        server = new StubHttpServer();
        environment = new MockEnvironment();
        client = new QidoRsDiscoveryClient(environment);

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic archive");
        endpoint.setQidoBaseUrl(server.baseUrl() + "/dcm4chee-arc/aets/TEST/rs/");
        endpoint.setPageSize(2);
        endpoint.setRequestTimeoutSeconds(2);
    }

    @AfterEach
    void tearDown() {
        server.close();
    }

    private static String study(int n, boolean withCounts) {
        return "{\"0020000D\":{\"vr\":\"UI\",\"Value\":[\"1.2.3.4." + n + "\"]},"
                + "\"00100020\":{\"vr\":\"LO\",\"Value\":[\"TEST-" + n + "\"]},"
                + "\"00100010\":{\"vr\":\"PN\",\"Value\":[{\"Alphabetic\":\"TESTPATIENT^SYNTHETIC" + n + "\"}]},"
                + "\"00100030\":{\"vr\":\"DA\",\"Value\":[\"19800101\"]},"
                + "\"00100040\":{\"vr\":\"CS\",\"Value\":[\"F\"]},"
                + "\"00080050\":{\"vr\":\"SH\",\"Value\":[\"ACC" + n + "\"]},"
                + "\"00080020\":{\"vr\":\"DA\",\"Value\":[\"20261001\"]},"
                + "\"00080030\":{\"vr\":\"TM\",\"Value\":[\"091500\"]},"
                + "\"00080061\":{\"vr\":\"CS\",\"Value\":[\"MR\",\"SR\"]},"
                + "\"00081030\":{\"vr\":\"LO\",\"Value\":[\"MRI BRAIN\"]}"
                + (withCounts
                        ? ",\"00201206\":{\"vr\":\"IS\",\"Value\":[4]},\"00201208\":{\"vr\":\"IS\",\"Value\":[" + (100 + n) + "]}"
                        : "")
                + "}";
    }

    // ------------------------------------------------------------ parsing

    @Test
    void aStudyIsMappedFromDicomJsonIncludingCountsAndModalities() throws Exception {
        server.respond(r -> Response.json("[" + study(1, true) + "]"));

        StudyListing listing = client.listStudies(endpoint, DAY, 50);

        assertEquals(1, listing.studies().size());
        assertFalse(listing.truncated());

        DiscoveredStudyData s = listing.studies().get(0);
        assertEquals("1.2.3.4.1", s.studyInstanceUid());
        assertEquals("TEST-1", s.patientId());
        assertEquals("TESTPATIENT^SYNTHETIC1", s.patientName());
        assertEquals(LocalDate.of(1980, 1, 1), s.patientBirthDate());
        assertEquals("F", s.patientSex());
        assertEquals("ACC1", s.accessionNumber());
        assertEquals(DAY, s.studyDate());
        assertEquals("091500", s.studyTime());
        assertEquals("MR,SR", s.modalities());
        assertEquals("MRI BRAIN", s.studyDescription());
        assertEquals(4, s.seriesCount());
        assertEquals(101, s.instanceCount());
    }

    @Test
    void missingCountsStayNullRatherThanBecomingZero() throws Exception {
        server.respond(r -> Response.json("[" + study(1, false) + "]"));

        DiscoveredStudyData s = client.listStudies(endpoint, DAY, 50).studies().get(0);

        assertNull(s.seriesCount());
        assertNull(s.instanceCount());
    }

    @Test
    void anEntryWithoutAStudyInstanceUidIsSkipped() throws Exception {
        server.respond(r -> Response.json("[{\"00100020\":{\"vr\":\"LO\",\"Value\":[\"X\"]}}," + study(2, true) + "]"));

        assertEquals(1, client.listStudies(endpoint, DAY, 50).studies().size());
    }

    @Test
    void noContentMeansNoStudies() throws Exception {
        server.respond(r -> Response.status(204));

        assertTrue(client.listStudies(endpoint, DAY, 50).studies().isEmpty());
    }

    // ------------------------------------------------------------ the request

    @Test
    void theRequestAsksForOneDayWithPagingAndTheOptionalAttributes() throws Exception {
        endpoint.setModalityFilter("MR");
        server.respond(r -> Response.status(204));

        client.listStudies(endpoint, DAY, 50);

        var request = server.requests().get(0);
        assertEquals("GET", request.method());
        assertEquals("/dcm4chee-arc/aets/TEST/rs/studies", request.path());
        assertTrue(request.query().contains("StudyDate=20261001"), request.query());
        assertTrue(request.query().contains("limit=2") && request.query().contains("offset=0"));
        assertTrue(request.query().contains("ModalitiesInStudy=MR"));
        assertTrue(request.query().contains("includefield=00201208"), "instance counts are requested explicitly");
        assertEquals("application/dicom+json", request.header("Accept"));
    }

    // ------------------------------------------------------------ paging

    @Test
    void severalPagesAreFetchedUntilAShortPage() throws Exception {
        server.respond(r -> {
            if (r.query().contains("offset=0")) {
                return Response.json("[" + study(1, true) + "," + study(2, true) + "]");
            }

            return Response.json("[" + study(3, true) + "]");
        });

        StudyListing listing = client.listStudies(endpoint, DAY, 50);

        assertEquals(3, listing.studies().size());
        assertFalse(listing.truncated());
        assertEquals(2, server.requests().size());
        assertTrue(server.requests().get(1).query().contains("offset=2"));
    }

    @Test
    void theCapStopsFetchingAndIsReportedAsTruncated() throws Exception {
        server.respond(r -> {
            int offset = Integer.parseInt(r.query().replaceAll(".*offset=(\\d+).*", "$1"));
            return Response.json("[" + study(offset + 1, true) + "," + study(offset + 2, true) + "]");
        });

        StudyListing listing = client.listStudies(endpoint, DAY, 3);

        assertEquals(3, listing.studies().size());
        assertTrue(listing.truncated(), "more studies exist than the cap allowed; the poller must not treat the day as fully listed");
        assertEquals(2, server.requests().size());
    }

    @Test
    void aServerThatIgnoresOffsetDoesNotCauseAnEndlessLoop() throws Exception {
        server.respond(r -> Response.json("[" + study(1, true) + "," + study(2, true) + "]"));

        StudyListing listing = client.listStudies(endpoint, DAY, 1000);

        assertEquals(2, listing.studies().size());
        assertEquals(2, server.requests().size(), "the repeated page is detected after one extra request");
    }

    // ------------------------------------------------------------ failures become typed, safe errors

    @Test
    void httpFailuresAreClassifiedWithoutLeakingUrlsOrBodies() {
        server.respond(r -> Response.status(401));
        DiscoveryException auth = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));
        assertEquals(Kind.AUTH, auth.kind());
        assertFalse(auth.allowsFallback(), "bad credentials are not fixed by trying C-FIND");

        server.respond(r -> Response.status(404));
        DiscoveryException unsupported = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));
        assertEquals(Kind.UNSUPPORTED, unsupported.kind());
        assertTrue(unsupported.allowsFallback());

        server.respond(r -> Response.status(503));
        DiscoveryException down = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));
        assertEquals(Kind.UNAVAILABLE, down.kind());

        assertFalse(down.getMessage().contains("127.0.0.1"), "the message must not contain the address: " + down.getMessage());
        assertFalse(down.getMessage().contains("dcm4chee"));
    }

    @Test
    void aBodyThatIsNotAStudyListIsAProtocolError() {
        server.respond(r -> Response.json("{\"not\":\"a list\"}"));
        assertEquals(Kind.PROTOCOL, assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10)).kind());

        server.respond(r -> Response.json("<html>oops</html>"));
        assertEquals(Kind.PROTOCOL, assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10)).kind());
    }

    @Test
    void aSlowArchiveTimesOut() {
        endpoint.setRequestTimeoutSeconds(1);
        server.respond(r -> Response.delayed(3000));

        DiscoveryException ex = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));

        assertEquals(Kind.TIMEOUT, ex.kind());
    }

    @Test
    void anUnreachableArchiveIsReportedAsUnreachable() throws Exception {
        endpoint.setQidoBaseUrl("http://127.0.0.1:1/rs");

        DiscoveryException ex = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));

        assertEquals(Kind.UNREACHABLE, ex.kind());
        assertTrue(ex.allowsFallback());
    }

    @Test
    void redirectsAreNeverFollowedSoACredentialCannotBeForwarded() throws Exception {
        try (StubHttpServer elsewhere = new StubHttpServer()) {
            elsewhere.respond(r -> Response.json("[" + study(9, true) + "]"));
            server.respond(r -> Response.redirect(elsewhere.baseUrl() + "/stolen"));

            assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));

            assertTrue(elsewhere.requests().isEmpty(), "the redirect target must never be contacted");
        }
    }

    // ------------------------------------------------------------ credentials

    @Test
    void basicCredentialsComeFromTheNamedVariableAndAreSentOnlyAsTheHeader() throws Exception {
        environment.setProperty("PRISM_DISCOVERY_TEST_CRED", "reader:s3cret-pass");
        endpoint.setQidoAuthType(QidoAuthType.BASIC);
        endpoint.setQidoCredentialEnv("PRISM_DISCOVERY_TEST_CRED");
        server.respond(r -> Response.status(204));

        client.listStudies(endpoint, DAY, 10);

        String expected = "Basic " + Base64.getEncoder().encodeToString("reader:s3cret-pass".getBytes());
        assertEquals(expected, server.requests().get(0).header("Authorization"));
        assertFalse(server.requests().get(0).query().contains("s3cret"), "never in the URL");
    }

    @Test
    void bearerTokensAreSupported() throws Exception {
        environment.setProperty("PRISM_DISCOVERY_TOKEN", "tok-123");
        endpoint.setQidoAuthType(QidoAuthType.BEARER);
        endpoint.setQidoCredentialEnv("PRISM_DISCOVERY_TOKEN");
        server.respond(r -> Response.status(204));

        client.listStudies(endpoint, DAY, 10);

        assertEquals("Bearer tok-123", server.requests().get(0).header("Authorization"));
    }

    @Test
    void anUnsetOrOutOfNamespaceVariableIsAConfigurationErrorAndNothingIsSent() {
        endpoint.setQidoAuthType(QidoAuthType.BASIC);
        endpoint.setQidoCredentialEnv("PRISM_DISCOVERY_NOT_SET");
        assertEquals(Kind.CONFIGURATION, assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10)).kind());

        // a secret that exists but is outside the allowed namespace must never be read, even if the record is tampered with
        environment.setProperty("PRISM_DB_PASSWORD", "database-secret");
        endpoint.setQidoCredentialEnv("PRISM_DB_PASSWORD");
        DiscoveryException ex = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));
        assertEquals(Kind.CONFIGURATION, ex.kind());

        assertTrue(server.requests().isEmpty(), "no request is made when the credential cannot be resolved safely");
        assertFalse(ex.getMessage().contains("database-secret"));
    }
}
