package com.bms.processing.service.sla;

import com.bms.processing.repository.CaseStatusEventRepository;
import com.bms.processing.repository.VendorStatusEventRepository;
import com.bms.processing.service.CaseRelatedDataPurger;
import org.springframework.stereotype.Component;

/** Workflow history belongs to the case: it goes when the case is permanently deleted. Audit rows stay. */
@Component
public class WorkflowHistoryCasePurger implements CaseRelatedDataPurger {

    private final CaseStatusEventRepository statusEvents;
    private final VendorStatusEventRepository vendorEvents;

    public WorkflowHistoryCasePurger(CaseStatusEventRepository statusEvents, VendorStatusEventRepository vendorEvents) {
        this.statusEvents = statusEvents;
        this.vendorEvents = vendorEvents;
    }

    @Override
    public void purge(Long caseId) {
        statusEvents.deleteByCaseRecordId(caseId);
        vendorEvents.deleteByCaseRecordId(caseId);
    }
}
