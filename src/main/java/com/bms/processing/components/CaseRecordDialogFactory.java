package com.bms.processing.components;

import com.bms.processing.components.order.OrderUi;
import com.bms.processing.components.order.OrdersPanel;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.config.CorrectionPolicy;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CaseCorrectionService;
import com.bms.processing.service.CaseIssueService;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.DicomConfigService;
import com.bms.processing.service.DicomRetrieveService;
import com.bms.processing.service.DicomService;
import com.bms.processing.service.PatientFileService;
import com.bms.processing.service.SecureShareService;
import com.bms.processing.service.SiteService;
import com.bms.processing.service.task.CaseOwnershipService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Single place that wires the service dependencies of {@link CaseRecordDialog}.
 * Views ask this factory for a dialog instead of each passing a dozen services,
 * so a new dialog dependency only has to be added here.
 */
@Component
public class CaseRecordDialogFactory {

    private final CaseRecordService caseRecordService;
    private final AuditEventService auditEventService;
    private final PatientFileService patientFileService;
    private final String baseStoragePath;
    private final DicomConfigService dicomConfigService;
    private final DicomService dicomService;
    private final DicomRetrieveService dicomRetrieveService;
    private final CurrentUserService currentUserService;
    private final CaseIssueService caseIssueService;
    private final SecureShareService secureShareService;
    private final CaseCorrectionService correctionService;
    private final CorrectionPolicy correctionPolicy;
    private final CaseOwnershipService ownershipService;
    private final SiteService siteService;
    private final OrderUi orderUi;

    public CaseRecordDialogFactory(
            CaseRecordService caseRecordService,
            AuditEventService auditEventService,
            PatientFileService patientFileService,
            @Value("${prism.files.storage-path}") String baseStoragePath,
            DicomConfigService dicomConfigService,
            DicomService dicomService,
            DicomRetrieveService dicomRetrieveService,
            CurrentUserService currentUserService,
            CaseIssueService caseIssueService,
            SecureShareService secureShareService,
            CaseCorrectionService correctionService,
            CorrectionPolicy correctionPolicy,
            CaseOwnershipService ownershipService,
            SiteService siteService,
            OrderUi orderUi
    ) {
        this.orderUi = orderUi;
        this.caseRecordService = caseRecordService;
        this.auditEventService = auditEventService;
        this.patientFileService = patientFileService;
        this.baseStoragePath = baseStoragePath;
        this.dicomConfigService = dicomConfigService;
        this.dicomService = dicomService;
        this.dicomRetrieveService = dicomRetrieveService;
        this.currentUserService = currentUserService;
        this.caseIssueService = caseIssueService;
        this.secureShareService = secureShareService;
        this.correctionService = correctionService;
        this.correctionPolicy = correctionPolicy;
        this.ownershipService = ownershipService;
        this.siteService = siteService;
    }

    /**
     * @param siteService only needed for modes that edit the site; when null the factory's own is used, so a page that picks
     *                    the mode dynamically cannot hand the dialog a null (10162026)
     */
    public CaseRecordDialog create(
            CaseRecordEntity record,
            CaseRecordDialog.Mode mode,
            Runnable afterSave,
            SiteService siteService
    ) {
        return new CaseRecordDialog(
                record,
                caseRecordService,
                mode,
                afterSave,
                siteService != null ? siteService : this.siteService,
                auditEventService,
                patientFileService,
                baseStoragePath,
                dicomConfigService,
                dicomService,
                dicomRetrieveService,
                currentUserService,
                caseIssueService,
                secureShareService,
                correctionService,
                correctionPolicy,
                record.getId() == null ? null
                        : new CaseOwnershipPanel(record, ownershipService),
                record.getId() == null ? null : new OrdersPanel(record, orderUi)
        );
    }
}
