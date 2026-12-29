package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
import com.bms.processing.service.discovery.StudyDiscoveryClient.StudyListing;
import com.bms.processing.support.TestCFindScp;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** C-FIND discovery over a real DICOM association to an in-process loopback service holding synthetic studies. */
class CFindDiscoveryClientTest {

    private static final LocalDate DAY = LocalDate.of(2026, 10, 1);

    private TestCFindScp scp;
    private DicomConfigRepository configs;
    private CFindDiscoveryClient client;
    private DicomDiscoveryEndpointEntity endpoint;

    @BeforeEach
    void setUp() throws Exception {
        scp = new TestCFindScp("TESTPACS", "PRISMTEST");
        configs = mock(DicomConfigRepository.class);
        client = new CFindDiscoveryClient(configs);

        endpoint = new DicomDiscoveryEndpointEntity();
        endpoint.setName("Synthetic");
        endpoint.setDicomConfigId(1L);

        useConfig("PRISMTEST", scp.port());
    }

    @AfterEach
    void tearDown() throws Exception {
        scp.close();
    }

    private void useConfig(String callingAe, int port) {
        DicomConfigEntity config = new DicomConfigEntity();
        config.setConfigName("Test");
        config.setRemoteAeTitle("TESTPACS");
        config.setRemoteHost("127.0.0.1");
        config.setRemotePort(port);
        config.setLocalAeTitle(callingAe);
        when(configs.findById(1L)).thenReturn(Optional.of(config));
    }

    @Test
    void studiesForTheRequestedDayAreListedWithCounts() throws Exception {
        scp.addStudy("1.2.3.1", "TEST-1", "TESTPATIENT^ONE", "20261001", "ACC1", 4, 120)
                .addStudy("1.2.3.2", "TEST-2", "TESTPATIENT^TWO", "20261001", "ACC2", 3, 90)
                .addStudy("1.2.3.9", "TEST-9", "TESTPATIENT^OTHERDAY", "20260930", "ACC9", 1, 10);

        StudyListing listing = client.listStudies(endpoint, DAY, 50);

        assertEquals(2, listing.studies().size(), "only the requested date is returned");
        assertFalse(listing.truncated());

        DiscoveredStudyData first = listing.studies().stream()
                .filter(s -> "1.2.3.1".equals(s.studyInstanceUid())).findFirst().orElseThrow();
        assertEquals("TEST-1", first.patientId());
        assertEquals("TESTPATIENT^ONE", first.patientName());
        assertEquals(LocalDate.of(1980, 1, 1), first.patientBirthDate());
        assertEquals("ACC1", first.accessionNumber());
        assertEquals(DAY, first.studyDate());
        assertEquals("MR", first.modalities());
        assertEquals(4, first.seriesCount());
        assertEquals(120, first.instanceCount());
    }

    @Test
    void anArchiveThatReportsNoCountsGivesNullsNotZeros() throws Exception {
        scp.addStudy("1.2.3.1", "TEST-1", "TESTPATIENT^ONE", "20261001", "ACC1", null, null);

        DiscoveredStudyData study = client.listStudies(endpoint, DAY, 50).studies().get(0);

        assertNull(study.seriesCount());
        assertNull(study.instanceCount());
    }

    @Test
    void noMatchesIsAnEmptyListing() throws Exception {
        StudyListing listing = client.listStudies(endpoint, DAY, 50);

        assertTrue(listing.studies().isEmpty());
        assertFalse(listing.truncated());
    }

    @Test
    void theQueryIsCancelledAtTheCapAndReportedAsTruncated() throws Exception {
        for (int i = 0; i < 6; i++) {
            scp.addStudy("1.2.3." + i, "TEST-" + i, "TESTPATIENT^N" + i, "20261001", "ACC" + i, 1, 10);
        }

        StudyListing listing = client.listStudies(endpoint, DAY, 3);

        assertEquals(3, listing.studies().size());
        assertTrue(listing.truncated(), "more exist than the cap; the day must not be treated as fully listed");
    }

    @Test
    void aCallingAeTitleTheArchiveDoesNotKnowIsAnAuthenticationProblem() {
        useConfig("INTRUDER", scp.port());

        DiscoveryException ex = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));

        assertEquals(Kind.AUTH, ex.kind());
        assertFalse(ex.allowsFallback());
    }

    @Test
    void anArchiveThatIsDownIsUnreachableAndAllowsFallback() {
        useConfig("PRISMTEST", 1);

        DiscoveryException ex = assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10));

        assertEquals(Kind.UNREACHABLE, ex.kind());
        assertTrue(ex.allowsFallback());
    }

    @Test
    void aMissingOrIncompleteConfigurationNeverOpensAConnection() {
        endpoint.setDicomConfigId(null);
        assertEquals(Kind.CONFIGURATION, assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10)).kind());

        endpoint.setDicomConfigId(2L);
        when(configs.findById(2L)).thenReturn(Optional.empty());
        assertEquals(Kind.CONFIGURATION, assertThrows(DiscoveryException.class, () -> client.listStudies(endpoint, DAY, 10)).kind());

        assertEquals(0, scp.queryCount());
    }
}
