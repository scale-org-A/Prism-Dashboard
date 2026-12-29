package com.bms.processing.service.sla;

import com.bms.processing.repository.CaseBlockedIntervalRepository;
import com.bms.processing.service.CaseRelatedDataPurger;
import org.springframework.stereotype.Component;

/** Blocked intervals belong to the case: they go when the case is permanently deleted. */
@Component
public class BlockedIntervalCasePurger implements CaseRelatedDataPurger {

    private final CaseBlockedIntervalRepository intervals;

    public BlockedIntervalCasePurger(CaseBlockedIntervalRepository intervals) {
        this.intervals = intervals;
    }

    @Override
    public void purge(Long caseId) {
        intervals.deleteByCaseId(caseId);
    }
}
