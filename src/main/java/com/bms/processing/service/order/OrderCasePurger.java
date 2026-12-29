package com.bms.processing.service.order;

import com.bms.processing.repository.PatientOrderEventRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import com.bms.processing.service.CaseRelatedDataPurger;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Removes the orders of a patient that is being permanently deleted (in the same transaction): the orders, their history
 * and the links to their files. The files themselves are patient files and are removed, with the rest of the patient's
 * files, by the deletion service. The order tasks go with the patient's other tasks. Audit lines survive.
 */
@Component
public class OrderCasePurger implements CaseRelatedDataPurger {

    private final PatientOrderRepository orders;
    private final PatientOrderEventRepository events;
    private final PatientOrderFileRepository files;

    public OrderCasePurger(PatientOrderRepository orders, PatientOrderEventRepository events, PatientOrderFileRepository files) {
        this.orders = orders;
        this.events = events;
        this.files = files;
    }

    @Override
    public void purge(Long caseId) {
        List<Long> ids = orders.idsForCase(caseId);

        if (!ids.isEmpty()) {
            events.deleteByOrderIds(ids);
            files.deleteByOrderIds(ids);
        }

        orders.deleteByCaseId(caseId);
    }
}
