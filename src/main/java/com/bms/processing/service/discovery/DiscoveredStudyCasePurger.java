package com.bms.processing.service.discovery;

import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.service.CaseRelatedDataPurger;
import org.springframework.stereotype.Component;

/**
 * When a case is permanently deleted, studies that were linked to it go back to the Upcoming "needs matching" list (they still exist in
 * the archive) instead of pointing at a record that is gone. They are also barred from creating a case on their own again, so the
 * next poll cannot bring a deleted patient back.
 */
@Component
public class DiscoveredStudyCasePurger implements CaseRelatedDataPurger {

    private final DiscoveredStudyRepository studies;

    public DiscoveredStudyCasePurger(DiscoveredStudyRepository studies) {
        this.studies = studies;
    }

    @Override
    public void purge(Long caseId) {
        studies.detachFromCase(caseId);
    }
}
