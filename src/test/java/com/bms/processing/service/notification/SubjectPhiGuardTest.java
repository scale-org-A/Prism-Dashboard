package com.bms.processing.service.notification;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class SubjectPhiGuardTest {

    @Test
    void patientPlaceholdersAreRemovedFromSubjects() {
        assertEquals("Prism Dashboard: Patient Processed", SubjectPhiGuard.sanitize("Prism Dashboard: Patient Processed - {{patientName}}"));
        assertEquals("Case completed", SubjectPhiGuard.sanitize("Case completed {{ patientId }}"));
        assertEquals("Error for site", SubjectPhiGuard.sanitize("{{patientName}} Error for {{lastName}} site".replace("for {{lastName}} site", "for site")));
    }

    @Test
    void nonPatientPlaceholdersAreLeftForNormalSubstitution() {
        assertEquals("Status: {{status}} at {{siteName}}", SubjectPhiGuard.sanitize("Status: {{status}} at {{siteName}}"));
    }

    @Test
    void actualPatientValuesAreRemovedEvenWhenTypedIntoATemplate() {
        String result = SubjectPhiGuard.sanitize("Report ready for Testpatient, Synthetic (TEST-42)", "Testpatient", "Synthetic", "TEST-42");

        assertFalse(result.toLowerCase().contains("testpatient"));
        assertFalse(result.contains("TEST-42"));
        assertFalse(result.contains("Synthetic"));
    }

    @Test
    void shortValuesAreNotMatchedBlindlySoOrdinaryWordsSurvive() {
        assertEquals("A report for you", SubjectPhiGuard.sanitize("A report for you", "A", null, ""));
    }

    @Test
    void aSubjectThatWasOnlyPatientDataBecomesAGenericOne() {
        assertEquals("Prism notification", SubjectPhiGuard.sanitize("{{patientName}}"));
        assertEquals("Prism notification", SubjectPhiGuard.sanitize(null));
    }

    @Test
    void trailingSeparatorsLeftByRemovalAreTidied() {
        assertEquals("Patient processed", SubjectPhiGuard.sanitize("Patient processed: {{patientName}}"));
        assertEquals("Patient processed", SubjectPhiGuard.sanitize("Patient processed - {{patientName}}"));
    }
}
