package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.QidoAuthType;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import com.bms.processing.support.StubHttpServer;
import com.bms.processing.support.StubHttpServer.Response;
import com.bms.processing.support.TestCFindScp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.Base64;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Series listings over both transports, against loopback stand-ins holding synthetic series. No real archive is contacted. */
class SeriesClientsTest {

    private static final String STUDY = "1.2.826.0.1.3680043.10.1";

    private StubHttpServer http;
    private TestCFindScp scp;
    private MockEnvironment environment;
    private QidoRsDiscoveryClient qido;
    private CFindDiscoveryClient cfind;
    private DicomConfigRepository configs;
    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() throws Exception {
        http = new StubHttpServer();
        scp = new TestCFindScp("TESTPACS", "PRISMTEST");
        environment = new MockEnvironment();
        qido = new QidoRsDiscoveryClient(environment);
        configs = mock(DicomConfigRepository.class);
        cfind = new CFindDiscoveryClient(configs);

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic");
        endpoint.setQidoBaseUrl(http.baseUrl() + "/dcm4chee-arc/aets/TEST/rs/");
        endpoint.setRequestTimeoutSeconds(2);
        endpoint.setDicomConfigId(1L);

        useConfig("PRISMTEST");
    }

    @AfterEach
    void tearDown() throws Exception {
        http.close();
        scp.close();
    }

    private void useConfig(String callingAe) {
        DicomConfigEntity config = new DicomConfigEntity();
        config.setConfigName("Test");
        config.setRemoteAeTitle("TESTPACS");
        config.setRemoteHost("127.0.0.1");
        config.setRemotePort(scp.port());
        config.setLocalAeTitle(callingAe);
        when(configs.findById(1L)).thenReturn(Optional.of(config));
    }

    private static String series(String uid, Integer number, String description) {
        return "{\"0020000E\":{\"vr\":\"UI\",\"Value\":[\"" + uid + "\"]}"
                + (number == null ? "" : ",\"00200011\":{\"vr\":\"IS\",\"Value\":[" + number + "]}")
                + ",\"00080060\":{\"vr\":\"CS\",\"Value\":[\"MR\"]}"
                + (description == null ? "" : ",\"0008103E\":{\"vr\":\"LO\",\"Value\":[\"" + description + "\"]}")
                + "}";
    }

    // ------------------------------------------------------------ QIDO-RS

    @Test
    void qidoMapsEveryReportedSeriesAttribute() throws Exception {
        http.respond(r -> Response.json("[{"
                + "\"0020000E\":{\"vr\":\"UI\",\"Value\":[\"1.2.3.1\"]},"
                + "\"00200011\":{\"vr\":\"IS\",\"Value\":[3]},"
                + "\"00080060\":{\"vr\":\"CS\",\"Value\":[\"MR\"]},"
                + "\"0008103E\":{\"vr\":\"LO\",\"Value\":[\"SAG T1 MPRAGE\"]},"
                + "\"00181030\":{\"vr\":\"LO\",\"Value\":[\"BRAIN_STD\"]},"
                + "\"00180024\":{\"vr\":\"SH\",\"Value\":[\"*tfl3d1\"]},"
                + "\"00080070\":{\"vr\":\"LO\",\"Value\":[\"SIEMENS\"]},"
                + "\"00201209\":{\"vr\":\"IS\",\"Value\":[176]}}]"));

        List<SeriesData> result = qido.listSeries(endpoint, STUDY);

        assertEquals(1, result.size());
        SeriesData s = result.get(0);
        assertEquals("1.2.3.1", s.seriesInstanceUid());
        assertEquals(3, s.seriesNumber());
        assertEquals("MR", s.modality());
        assertEquals("SAG T1 MPRAGE", s.seriesDescription());
        assertEquals("BRAIN_STD", s.protocolName());
        assertEquals("*tfl3d1", s.sequenceName());
        assertEquals("SIEMENS", s.manufacturer());
        assertEquals(176, s.instanceCount());
        assertEquals("#3 SAG T1 MPRAGE", s.label());
    }

    @Test
    void qidoAsksForTheStudysSeriesAndTheOptionalAttributesExplicitly() throws Exception {
        http.respond(r -> Response.json("[]"));

        qido.listSeries(endpoint, STUDY);

        StubHttpServer.Request request = http.requests().get(0);
        assertEquals("GET", request.method());
        assertEquals("/dcm4chee-arc/aets/TEST/rs/studies/" + STUDY + "/series", request.path());
        assertEquals("application/dicom+json", request.header("Accept"));

        for (String tag : List.of("0008103E", "00181030", "00180024", "00080070", "00200011", "00080060", "00201209")) {
            assertTrue(request.query().contains("includefield=" + tag), "asks for " + tag);
        }
    }

    @Test
    void qidoNotReportedAttributesStayNullInsteadOfBecomingEmptyOrZero() throws Exception {
        http.respond(r -> Response.json("[" + series("1.2.3.9", null, null) + "]"));

        SeriesData s = qido.listSeries(endpoint, STUDY).get(0);

        assertNull(s.seriesNumber());
        assertNull(s.seriesDescription());
        assertNull(s.protocolName());
        assertNull(s.sequenceName());
        assertNull(s.manufacturer());
        assertNull(s.instanceCount());
        assertEquals("(no description)", s.label());
    }

    @Test
    void qidoSkipsSeriesWithoutAUidAndCollapsesDuplicates() throws Exception {
        http.respond(r -> Response.json("[" + series("1.2.3.1", 1, "A") + ",{\"0008103E\":{\"vr\":\"LO\",\"Value\":[\"no uid\"]}},"
                + series("1.2.3.1", 1, "A again") + "," + series("1.2.3.2", 2, "B") + "]"));

        List<SeriesData> result = qido.listSeries(endpoint, STUDY);

        assertEquals(List.of("1.2.3.1", "1.2.3.2"), result.stream().map(SeriesData::seriesInstanceUid).toList());
        assertEquals("A", result.get(0).seriesDescription(), "the first report of a series wins");
    }

    @Test
    void qidoRefusesAnIdentifierThatIsNotADicomUidBeforeAnyRequestIsSent() {
        for (String bad : new String[] {"../../etc/passwd", "1.2.3;DROP", "1.2.3/series", "", null, "1.2..3", "1." + "2".repeat(70)}) {
            DiscoveryException ex = assertThrows(DiscoveryException.class, () -> qido.listSeries(endpoint, bad));

            assertEquals(Kind.CONFIGURATION, ex.kind(), String.valueOf(bad));
        }

        assertTrue(http.requests().isEmpty(), "nothing reached the archive");
    }

    @Test
    void qidoAnEmptyAnswerIsAnEmptyList() throws Exception {
        http.respond(r -> Response.status(204));

        assertTrue(qido.listSeries(endpoint, STUDY).isEmpty());
    }

    @Test
    void qidoErrorsBecomeTypedFailuresWithFixedMessages() {
        http.respond(r -> Response.status(404));
        assertEquals(Kind.UNSUPPORTED, assertThrows(DiscoveryException.class, () -> qido.listSeries(endpoint, STUDY)).kind());

        http.respond(r -> Response.status(401));
        DiscoveryException auth = assertThrows(DiscoveryException.class, () -> qido.listSeries(endpoint, STUDY));
        assertEquals(Kind.AUTH, auth.kind());
        assertTrue(!auth.allowsFallback(), "a second method will not fix wrong credentials");

        http.respond(r -> Response.status(500));
        assertEquals(Kind.UNAVAILABLE, assertThrows(DiscoveryException.class, () -> qido.listSeries(endpoint, STUDY)).kind());

        http.respond(r -> Response.json("{\"not\":\"a list\"}"));
        assertEquals(Kind.PROTOCOL, assertThrows(DiscoveryException.class, () -> qido.listSeries(endpoint, STUDY)).kind());
    }

    @Test
    void qidoAStudyWithMoreSeriesThanCanBeJudgedIsRefusedNotTruncated() {
        StringBuilder body = new StringBuilder("[");

        for (int i = 0; i < QidoRsDiscoveryClient.MAX_SERIES; i++) {
            body.append(i == 0 ? "" : ",").append(series("1.2.3." + (i + 1), i, "S" + i));
        }

        http.respond(r -> Response.json(body.append("]").toString()));

        DiscoveryException ex = assertThrows(DiscoveryException.class, () -> qido.listSeries(endpoint, STUDY));

        assertEquals(Kind.PROTOCOL, ex.kind(), "judging a partial list could report a false failure");
    }

    @Test
    void qidoSendsTheConfiguredCredentialAndNeverFollowsARedirect() throws Exception {
        environment.setProperty("PRISM_DISCOVERY_TEST_CRED", "reader:s3cret-pass");
        endpoint.setQidoAuthType(QidoAuthType.BASIC);
        endpoint.setQidoCredentialEnv("PRISM_DISCOVERY_TEST_CRED");
        http.respond(r -> Response.json("[]"));

        qido.listSeries(endpoint, STUDY);

        assertEquals("Basic " + Base64.getEncoder().encodeToString("reader:s3cret-pass".getBytes()), http.requests().get(0).header("Authorization"));

        try (StubHttpServer elsewhere = new StubHttpServer()) {
            http.respond(r -> Response.redirect(elsewhere.baseUrl() + "/stolen"));

            assertThrows(DiscoveryException.class, () -> qido.listSeries(endpoint, STUDY));
            assertTrue(elsewhere.requests().isEmpty(), "the redirect target must never be contacted");
        }
    }

    // ------------------------------------------------------------ C-FIND

    @Test
    void cfindListsOnlyTheRequestedStudysSeriesWithWhatTheArchiveReports() throws Exception {
        scp.addSeries(STUDY, "1.2.3.1", 1, "MR", "SAG T1 MPRAGE", "BRAIN_STD", "*tfl3d1", "SIEMENS", 176)
                .addSeries(STUDY, "1.2.3.2", 2, "MR", "AX FLAIR", null, null, null, null)
                .addSeries("1.2.826.0.1.3680043.10.2", "9.9.9.1", 1, "CT", "OTHER STUDY", null, null, null, 5);

        List<SeriesData> result = cfind.listSeries(endpoint, STUDY);

        assertEquals(2, result.size(), "the other study's series are not returned");
        SeriesData first = result.stream().filter(s -> s.seriesInstanceUid().equals("1.2.3.1")).findFirst().orElseThrow();
        assertEquals(1, first.seriesNumber());
        assertEquals("MR", first.modality());
        assertEquals("SAG T1 MPRAGE", first.seriesDescription());
        assertEquals("BRAIN_STD", first.protocolName());
        assertEquals("*tfl3d1", first.sequenceName());
        assertEquals("SIEMENS", first.manufacturer());
        assertEquals(176, first.instanceCount());

        SeriesData flair = result.stream().filter(s -> s.seriesInstanceUid().equals("1.2.3.2")).findFirst().orElseThrow();
        assertNull(flair.protocolName(), "an attribute the archive leaves out stays null");
        assertNull(flair.sequenceName());
        assertNull(flair.manufacturer());
        assertNull(flair.instanceCount());
    }

    @Test
    void cfindAStudyWithNoSeriesIsAnEmptyList() throws Exception {
        assertTrue(cfind.listSeries(endpoint, STUDY).isEmpty());
    }

    @Test
    void cfindRefusesAnIdentifierThatIsNotADicomUidBeforeAnyAssociationIsOpened() {
        for (String bad : new String[] {"1.2.3' OR '1'='1", "abc", ""}) {
            assertEquals(Kind.CONFIGURATION, assertThrows(DiscoveryException.class, () -> cfind.listSeries(endpoint, bad)).kind());
        }

        assertEquals(0, scp.queryCount());
    }

    @Test
    void cfindARejectedAssociationIsAnAuthenticationFailure() {
        useConfig("INTRUDER");

        assertEquals(Kind.AUTH, assertThrows(DiscoveryException.class, () -> cfind.listSeries(endpoint, STUDY)).kind());
    }

    @Test
    void cfindWithoutAConfigurationFailsWithAConfigurationError() {
        endpoint.setDicomConfigId(null);

        assertEquals(Kind.CONFIGURATION, assertThrows(DiscoveryException.class, () -> cfind.listSeries(endpoint, STUDY)).kind());
    }
}
