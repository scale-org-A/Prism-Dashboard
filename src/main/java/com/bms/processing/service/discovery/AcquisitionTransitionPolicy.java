package com.bms.processing.service.discovery;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;

/**
 * Decides whether a discovered study may move a case from Upcoming/Verifying to Acquired. The only implementation is
 * {@link StaffConfirmedTransitionPolicy}: a person always makes the call. The interface exists so that a future,
 * explicitly configured automation can be added as another implementation without touching the callers; nothing
 * selects it today, and {@code prism.discovery.transition-mode} is validated at start-up so it cannot be switched on by accident.
 */
public interface AcquisitionTransitionPolicy {

    record Decision(boolean allowed, String refusal) {
        public static Decision allow() {
            return new Decision(true, null);
        }

        public static Decision refuse(String reason) {
            return new Decision(false, reason);
        }
    }

    /**
     * @param unsettledOverrideReason why staff want to proceed although the study is not known to be complete; may be null
     */
    Decision evaluate(DiscoveredStudyEntity study, CaseRecordEntity record, String unsettledOverrideReason);
}
