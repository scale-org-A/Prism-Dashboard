package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.repository.CaseRecordRepository;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * "A third-party processing step failed" applies while that vendor still reports ERROR on the case. The alert's key is
 * {@code VENDOR:caseId:VENDOR:epochMillis}. Another vendor's error on the same case keeps its own alert.
 */
@Component
public class VendorCondition implements ConditionCheck {

    private final CaseRecordRepository cases;

    public VendorCondition(CaseRecordRepository cases) {
        this.cases = cases;
    }

    @Override
    public Set<NotificationCategory> categories() {
        return Set.of(NotificationCategory.THIRD_PARTY_FAILURE);
    }

    @Override
    public Map<Long, ResolutionReason> ended(List<NotificationEntity> active) {
        Map<Long, ResolutionReason> ended = new HashMap<>();
        Map<Long, CaseRecordEntity> byId = cases.findAllById(active.stream().map(NotificationEntity::getCaseRecordId)
                        .filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(CaseRecordEntity::getId, Function.identity()));

        for (NotificationEntity n : active) {
            String vendor = ConditionCheck.textAt(n, 2);

            if (n.getCaseRecordId() == null || vendor == null) {
                continue;
            }

            CaseRecordEntity c = byId.get(n.getCaseRecordId());
            ThirdPartyStatus status = c == null ? null : switch (vendor) {
                case "IMEKA" -> c.getImekaStatus();
                case "DURAMAP" -> c.getDuramapStatus();
                case "NEUROREADER" -> c.getNeuroreaderStatus();
                default -> null;
            };

            if (c == null || c.isPendingDeletion()) {
                ended.put(n.getId(), ResolutionReason.CONDITION_ENDED);
            } else if (status != null && status != ThirdPartyStatus.ERROR) {
                ended.put(n.getId(), ResolutionReason.VENDOR_RECOVERED);
            }
        }

        return ended;
    }
}
