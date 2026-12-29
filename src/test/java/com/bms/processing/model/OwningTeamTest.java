package com.bms.processing.model;

import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OwningTeamTest {

    @Test
    void theNamedStatusesMapToTheOrganizationsTheSpecificationGives() {
        assertEquals(Optional.of(OwningTeam.PRISM), OwningTeam.forStatus(PatientStatus.UPCOMING));
        assertEquals(Optional.of(OwningTeam.PRISM), OwningTeam.forStatus(PatientStatus.ACQUIRED));
        assertEquals(Optional.of(OwningTeam.PRISM), OwningTeam.forStatus(PatientStatus.PROCESSING));
        assertEquals(Optional.of(OwningTeam.BMS), OwningTeam.forStatus(PatientStatus.PROCESSED));
        assertEquals(Optional.of(OwningTeam.BMS), OwningTeam.forStatus(PatientStatus.COMPLETED));
    }

    @Test
    void everyOtherStatusHasADecidedOwnerSoNoNewStatusIsSilentlyUnowned() {
        assertEquals(Optional.of(OwningTeam.PRISM), OwningTeam.forStatus(PatientStatus.VERIFYING), "still being checked in, before images are received");

        for (PatientStatus blocked : new PatientStatus[] {PatientStatus.ON_HOLD, PatientStatus.MISSING_DATA, PatientStatus.RESCAN_REQUIRED,
                PatientStatus.REPORT_CORRECTION_REQUIRED}) {
            assertEquals(Optional.of(OwningTeam.PRISM), OwningTeam.forStatus(blocked), blocked + ": the problem is Prism's to fix");
        }

        assertTrue(OwningTeam.forStatus(PatientStatus.CANCELLED).isEmpty());
        assertTrue(OwningTeam.forStatus(null).isEmpty());

        for (PatientStatus status : PatientStatus.values()) {
            assertEquals(status != PatientStatus.CANCELLED, OwningTeam.forStatus(status).isPresent(), status.name());
        }
    }

    @Test
    void anOperatorIsPickedOnlyWhenImagesAreReceivedOrACaseMovesIntoProcessing() {
        assertTrue(OwningTeam.pickOperator(PatientStatus.UPCOMING, PatientStatus.ACQUIRED));
        assertTrue(OwningTeam.pickOperator(PatientStatus.VERIFYING, PatientStatus.ACQUIRED));
        assertTrue(OwningTeam.pickOperator(PatientStatus.ACQUIRED, PatientStatus.PROCESSING));
        assertTrue(OwningTeam.pickOperator(PatientStatus.ON_HOLD, PatientStatus.PROCESSING));
        assertTrue(OwningTeam.pickOperator(PatientStatus.PROCESSED, PatientStatus.PROCESSING));

        assertFalse(OwningTeam.pickOperator(PatientStatus.PROCESSING, PatientStatus.PROCESSED));
        assertFalse(OwningTeam.pickOperator(PatientStatus.PROCESSED, PatientStatus.COMPLETED));
        assertFalse(OwningTeam.pickOperator(PatientStatus.PROCESSING, PatientStatus.ACQUIRED), "moving back to acquired is not marking received");
        assertFalse(OwningTeam.pickOperator(PatientStatus.PROCESSING, PatientStatus.ON_HOLD));
    }
}
