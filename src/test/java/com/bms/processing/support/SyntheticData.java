package com.bms.processing.support;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;

import java.time.LocalDate;

/** Obviously fake patients. No real PHI belongs in tests. */
public final class SyntheticData {

    private SyntheticData() {
    }

    public static CaseRecordEntity adultCase(String suffix) {
        CaseRecordEntity record = new CaseRecordEntity();
        record.setPatientLastName("Testpatient" + suffix);
        record.setPatientFirstName("Synthetic");
        record.setPatientId("TEST-" + suffix);
        record.setSiteName("Test Site");
        record.setPatientStatus(PatientStatus.PROCESSING);
        record.setDateOfBirth(LocalDate.of(1980, 1, 1));
        record.setDateScanned(LocalDate.of(2026, 1, 15));
        return record;
    }

    public static CaseRecordEntity minorCase(String suffix) {
        CaseRecordEntity record = adultCase(suffix);
        record.setDateOfBirth(LocalDate.now().minusYears(10));
        return record;
    }
}
