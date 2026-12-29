package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.PatientStatus;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An Upcoming case built from study metadata (synthetic values only). */
class StudyCaseFactoryTest {

    private static DiscoveredStudyEntity study(String name, String patientId, String accession) {
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setStudyInstanceUid("1.2.826.0.1.3680043.8.498.1");
        s.setPatientName(name);
        s.setPatientId(patientId);
        s.setAccessionNumber(accession);
        s.setPatientBirthDate(LocalDate.of(1975, 3, 4));
        s.setPatientSex("F");
        s.setStudyDate(LocalDate.of(2026, 10, 12));
        return s;
    }

    private static DicomDiscoveryEndpointEntity endpoint() {
        DicomDiscoveryEndpointEntity e = new DicomDiscoveryEndpointEntity();
        e.setSiteName("Test Site");
        return e;
    }

    @Test
    void aCaseIsBuiltFromTheStudysOwnMetadataAsUpcoming() {
        CaseRecordEntity c = StudyCaseFactory.from(study("TESTPATIENT^SYNTHETIC^Q", "TEST-1", "ACC-1"), endpoint()).orElseThrow();

        assertEquals("TESTPATIENT", c.getPatientLastName());
        assertEquals("SYNTHETIC", c.getPatientFirstName());
        assertEquals("TEST-1", c.getPatientId());
        assertEquals("ACC-1", c.getAccessionNumber());
        assertEquals(LocalDate.of(1975, 3, 4), c.getDateOfBirth());
        assertEquals("F", c.getSex());
        assertEquals(LocalDate.of(2026, 10, 12), c.getDateScanned());
        assertEquals("Test Site", c.getSiteName());
        assertEquals(PatientStatus.UPCOMING, c.getPatientStatus());
    }

    @Test
    void theCaseIsNotLinkedToTheStudyUntilStaffConfirmTheAssociation() {
        CaseRecordEntity c = StudyCaseFactory.from(study("TESTPATIENT^SYNTHETIC", "TEST-1", null), endpoint()).orElseThrow();

        assertNull(c.getStudyInstanceUid());
        assertFalse(Boolean.TRUE.equals(c.getDicomLinked()));
    }

    @Test
    void aNameWithoutACaretIsTheFamilyName() {
        CaseRecordEntity c = StudyCaseFactory.from(study("TESTPATIENT", "TEST-1", null), endpoint()).orElseThrow();

        assertEquals("TESTPATIENT", c.getPatientLastName());
        assertNull(c.getPatientFirstName());
    }

    @Test
    void blankPartsBecomeNullNotEmptyStrings() {
        CaseRecordEntity c = StudyCaseFactory.from(study(" TESTPATIENT ^ ", "  ", "ACC-9"), endpoint()).orElseThrow();

        assertEquals("TESTPATIENT", c.getPatientLastName());
        assertNull(c.getPatientFirstName());
        assertNull(c.getPatientId());
        assertEquals("ACC-9", c.getAccessionNumber());
    }

    @Test
    void noSurnameMeansNoCase() {
        assertTrue(StudyCaseFactory.from(study(null, "TEST-1", "ACC-1"), endpoint()).isEmpty());
        assertTrue(StudyCaseFactory.from(study("  ", "TEST-1", "ACC-1"), endpoint()).isEmpty());
        assertTrue(StudyCaseFactory.from(study("^SYNTHETIC", "TEST-1", "ACC-1"), endpoint()).isEmpty(), "a given name alone is not a name");
    }

    @Test
    void noIdentifierAtAllMeansNoCase() {
        assertFalse(StudyCaseFactory.hasEnoughMetadata(study("TESTPATIENT^SYNTHETIC", null, null)));
        assertFalse(StudyCaseFactory.hasEnoughMetadata(study("TESTPATIENT^SYNTHETIC", " ", "")));
        assertTrue(StudyCaseFactory.hasEnoughMetadata(study("TESTPATIENT^SYNTHETIC", "TEST-1", null)));
        assertTrue(StudyCaseFactory.hasEnoughMetadata(study("TESTPATIENT^SYNTHETIC", null, "ACC-1")));
    }

    @Test
    void anEndpointWithoutASiteLeavesTheSiteEmpty() {
        assertNull(StudyCaseFactory.from(study("TESTPATIENT^SYNTHETIC", "TEST-1", null), new DicomDiscoveryEndpointEntity()).orElseThrow().getSiteName());
        assertNull(StudyCaseFactory.from(study("TESTPATIENT^SYNTHETIC", "TEST-1", null), null).orElseThrow().getSiteName());
    }
}
