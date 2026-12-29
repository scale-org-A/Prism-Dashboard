package com.bms.processing.service.order;

import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.service.AuditEventService;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;

/**
 * Revokes the secure shares that include files of an order, when the order is cancelled or its files are removed by the
 * retention policy. Internal engine: the callers have already decided that this must happen; it is not reachable from the UI.
 * It joins the caller's transaction, so the revocation and the order change are saved together.
 */
@Component
public class OrderShareRevoker {

    private final PatientOrderFileRepository orderFiles;
    private final CaseSecureShareRepository shares;
    private final AuditEventService audit;
    private final Clock clock;

    public OrderShareRevoker(PatientOrderFileRepository orderFiles, CaseSecureShareRepository shares, AuditEventService audit, Clock clock) {
        this.orderFiles = orderFiles;
        this.shares = shares;
        this.audit = audit;
        this.clock = clock;
    }

    /** @return how many shares were revoked */
    @Transactional(propagation = Propagation.MANDATORY)
    public int revokeSharesOf(Long orderId, Long caseId, String actor) {
        List<Long> fileIds = orderFiles.findByOrderIdOrderByUploadedAtAscIdAsc(orderId).stream()
                .map(PatientOrderFileEntity::getPatientFileId)
                .toList();

        if (fileIds.isEmpty()) {
            return 0;
        }

        int revoked = 0;

        for (CaseSecureShareEntity share : shares.findByFileIds(fileIds)) {
            if (share.getRevokedAt() == null) {
                share.setRevokedAt(LocalDateTime.now(clock));
                shares.save(share);
                revoked++;

                audit.logEvent(caseId, "SECURE_SHARE_REVOKED", "Secure share " + share.getId() + " revoked with order #" + orderId,
                        "ACTIVE", "REVOKED", actor, false);
            }
        }

        return revoked;
    }
}
