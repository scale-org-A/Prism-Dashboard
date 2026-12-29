package com.bms.processing.service.order;

import com.bms.processing.config.AccessPolicy;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.entity.PatientOrderFileEntity;
import com.bms.processing.repository.CaseSecureShareRepository;
import com.bms.processing.repository.PatientOrderFileRepository;
import com.bms.processing.repository.PatientOrderRepository;
import org.springframework.security.core.Authentication;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Lets BMS share the files of an order that Prism has handed over, without giving BMS the general right to share patient
 * files. It is an extra way through the guard of {@code SecureShareService} (ADMIN and USER keep the general right), and it
 * is narrow:
 *
 * <ul>
 *   <li>the caller must be allowed to place orders (BMS or an administrator)</li>
 *   <li>EVERY file must be a ZIP of an order of that same patient, still stored, and the order must be READY_FOR_BMS or
 *       COMPLETED (never while Prism is preparing it, never once cancelled)</li>
 * </ul>
 *
 * Everything else about a share (the recipient, the verification code, expiry, limits, revocation, the audit trail) is the
 * existing secure-share implementation, unchanged. Revoking is allowed for the person who created the share.
 */
@Component("orderShares")
public class OrderShareAccess {

    private final AccessPolicy access;
    private final PatientOrderFileRepository orderFiles;
    private final PatientOrderRepository orders;
    private final CaseSecureShareRepository shares;

    public OrderShareAccess(AccessPolicy access, PatientOrderFileRepository orderFiles, PatientOrderRepository orders,
                            CaseSecureShareRepository shares) {
        this.access = access;
        this.orderFiles = orderFiles;
        this.orders = orders;
        this.shares = shares;
    }

    public boolean mayShare(Authentication authentication, CaseRecordEntity caseRecord, Set<PatientFileEntity> files) {
        if (!access.canRequestOrders(authentication) || caseRecord == null || caseRecord.getId() == null
                || files == null || files.isEmpty()) {
            return false;
        }

        Set<Long> ids = files.stream().map(PatientFileEntity::getId).collect(Collectors.toSet());

        if (ids.contains(null)) {
            return false;
        }

        Map<Long, PatientOrderFileEntity> links = orderFiles.findByPatientFileIdIn(ids).stream()
                .collect(Collectors.toMap(PatientOrderFileEntity::getPatientFileId, Function.identity(), (a, b) -> a));

        if (links.size() != ids.size()) {
            return false;
        }

        Map<Long, PatientOrderEntity> byId = orders.findAllById(
                        links.values().stream().map(PatientOrderFileEntity::getOrderId).collect(Collectors.toSet())).stream()
                .collect(Collectors.toMap(PatientOrderEntity::getId, Function.identity()));

        for (PatientFileEntity file : files) {
            PatientOrderFileEntity link = links.get(file.getId());
            PatientOrderEntity order = link == null ? null : byId.get(link.getOrderId());

            if (order == null
                    || link.getPurgedAt() != null
                    || !order.getStatus().isDeliverable()
                    || !caseRecord.getId().equals(order.getCaseRecordId())
                    || !caseRecord.getId().equals(file.getCaseRecordId())) {
                return false;
            }
        }

        return true;
    }

    /** BMS may revoke a share it created, as long as the share holds only order files. */
    public boolean mayRevoke(Authentication authentication, Long shareId) {
        if (!access.canRequestOrders(authentication) || shareId == null || authentication.getName() == null) {
            return false;
        }

        return shares.findById(shareId).map(share -> {
            if (!authentication.getName().equals(share.getCreatedBy()) && !access.isAdmin(authentication)) {
                return false;
            }

            List<Long> fileIds = shares.findFilesByShareId(shareId).stream().map(PatientFileEntity::getId).toList();

            return !fileIds.isEmpty() && orderFiles.findByPatientFileIdIn(fileIds).size() == fileIds.size();
        }).orElse(false);
    }
}
