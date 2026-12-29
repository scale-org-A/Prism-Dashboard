package com.bms.processing.service.sla;

import com.bms.processing.model.PatientStatus;

import java.util.List;

/**
 * Everything known about when a case moved. {@code transitions} are in any order; the calculator sorts them.
 * {@code beginsAtCreation} is true when the creation of the case is part of the record, which is the only way the
 * time spent waiting for images can be known.
 */
public record CaseHistory(
        Long caseId,
        PatientStatus currentStatus,
        List<Transition> transitions,
        List<VendorEvent> vendorEvents,
        boolean beginsAtCreation
) {
}
