package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.QidoAuthType;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscoveryEndpointValidatorTest {

    private static DicomDiscoveryEndpointEntity valid() {
        DicomDiscoveryEndpointEntity e = new DicomDiscoveryEndpointEntity();
        e.setName("Main archive");
        e.setMethod(DiscoveryMethod.QIDO_ONLY);
        e.setQidoBaseUrl("https://archive.example.test/dcm4chee-arc/aets/MAIN/rs");
        return e;
    }

    private static boolean mentions(List<String> problems, String text) {
        return problems.stream().anyMatch(p -> p.toLowerCase().contains(text.toLowerCase()));
    }

    @Test
    void aSensibleConfigurationHasNoProblems() {
        assertEquals(List.of(), DiscoveryEndpointValidator.problems(valid()));
    }

    @Test
    void pollingCannotBeConfiguredToHammerTheArchive() {
        DicomDiscoveryEndpointEntity e = valid();
        e.setPollIntervalSeconds(5);

        assertTrue(mentions(DiscoveryEndpointValidator.problems(e), "poll interval"));

        e.setPollIntervalSeconds(60);
        e.setPageSize(100_000);
        assertTrue(mentions(DiscoveryEndpointValidator.problems(e), "page size"));
    }

    @Test
    void methodSpecificSettingsAreRequired() {
        DicomDiscoveryEndpointEntity qido = valid();
        qido.setQidoBaseUrl(" ");
        assertTrue(mentions(DiscoveryEndpointValidator.problems(qido), "base url"));

        DicomDiscoveryEndpointEntity cfind = valid();
        cfind.setMethod(DiscoveryMethod.CFIND_ONLY);
        cfind.setQidoBaseUrl(null);
        assertTrue(mentions(DiscoveryEndpointValidator.problems(cfind), "dicom configuration"));

        cfind.setDicomConfigId(3L);
        assertEquals(List.of(), DiscoveryEndpointValidator.problems(cfind));
    }

    @Test
    void urlsMustBePlainHttpWithoutEmbeddedCredentialsOrMetadataAddresses() {
        for (String bad : List.of(
                "ftp://archive.example.test/rs",
                "file:///etc/passwd",
                "https://user:secret@archive.example.test/rs",
                "https://archive.example.test/rs?x=1",
                "http://169.254.169.254/latest/meta-data",
                "not a url")) {
            DicomDiscoveryEndpointEntity e = valid();
            e.setQidoBaseUrl(bad);

            assertTrue(!DiscoveryEndpointValidator.problems(e).isEmpty(), "must be rejected: " + bad);
        }

        DicomDiscoveryEndpointEntity local = valid();
        local.setQidoBaseUrl("http://10.0.0.5:8080/rs");
        assertEquals(List.of(), DiscoveryEndpointValidator.problems(local), "private addresses are legitimate for an on-premises archive");
    }

    @Test
    void credentialsAreOnlyEverANamedVariableInTheDiscoveryNamespace() {
        DicomDiscoveryEndpointEntity e = valid();
        e.setQidoAuthType(QidoAuthType.BASIC);

        e.setQidoCredentialEnv("PRISM_DB_PASSWORD");
        assertTrue(mentions(DiscoveryEndpointValidator.problems(e), "PRISM_DISCOVERY_"),
                "an existing server secret must not be selectable as a credential");

        e.setQidoCredentialEnv("reader:hunter2");
        assertTrue(!DiscoveryEndpointValidator.problems(e).isEmpty(), "a password typed into the field is rejected, never stored");

        e.setQidoCredentialEnv("PRISM_DISCOVERY_MAIN_ARCHIVE");
        assertEquals(List.of(), DiscoveryEndpointValidator.problems(e));

        e.setQidoAuthType(QidoAuthType.NONE);
        assertTrue(mentions(DiscoveryEndpointValidator.problems(e), "only used with"));
    }

    @Test
    void validateOrThrowListsEveryProblemInOneMessage() {
        DicomDiscoveryEndpointEntity e = valid();
        e.setName("");
        e.setLookbackDays(0);

        IllegalArgumentException ex = assertThrows(IllegalArgumentException.class, () -> DiscoveryEndpointValidator.validateOrThrow(e));

        assertTrue(ex.getMessage().contains("name") && ex.getMessage().contains("Look-back"));
    }

    @Test
    void theModalityFilterMustBeADicomCode() {
        DicomDiscoveryEndpointEntity e = valid();
        e.setModalityFilter("MR");
        assertEquals(List.of(), DiscoveryEndpointValidator.problems(e));

        e.setModalityFilter("mr; drop table");
        assertTrue(mentions(DiscoveryEndpointValidator.problems(e), "modality"));
    }
}
