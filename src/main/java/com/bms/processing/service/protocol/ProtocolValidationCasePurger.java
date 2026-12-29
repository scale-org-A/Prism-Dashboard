package com.bms.processing.service.protocol;

import com.bms.processing.repository.ProtocolValidationRepository;
import com.bms.processing.service.CaseRelatedDataPurger;
import org.springframework.stereotype.Component;

/**
 * When a case is permanently deleted, the protocol results of its studies stay with the study (which goes back to the
 * incoming queue) but lose the link to the case and to the case's issue, which is deleted with the case.
 */
@Component
public class ProtocolValidationCasePurger implements CaseRelatedDataPurger {

    private final ProtocolValidationRepository validations;

    public ProtocolValidationCasePurger(ProtocolValidationRepository validations) {
        this.validations = validations;
    }

    @Override
    public void purge(Long caseId) {
        validations.detachFromCase(caseId);
    }
}
