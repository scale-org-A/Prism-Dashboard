package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.PatientOrderEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.OrderStatus;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.repository.PatientOrderRepository;
import org.springframework.stereotype.Component;

import java.util.EnumSet;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Order alerts apply while the order is in the state the alert asks someone to deal with:
 * <ul>
 *   <li>created, nearing its deadline, overdue, escalated: while Prism still has to prepare it (requested, in progress, blocked)</li>
 *   <li>blocked: while the order is blocked</li>
 *   <li>ready for BMS: while it waits for BMS to complete it</li>
 * </ul>
 * The key is {@code ORDER:orderId:KIND[:stamp]} or {@code ORDERDL:orderId:STEP}. Informational order notices (claimed,
 * completed, cancelled) describe something that happened, not a condition, and are never resolved here.
 */
@Component
public class OrderCondition implements ConditionCheck {

    private static final Set<NotificationCategory> PRISM_TO_PREPARE = EnumSet.of(NotificationCategory.ORDER_CREATED,
            NotificationCategory.ORDER_DEADLINE_NEAR, NotificationCategory.ORDER_OVERDUE, NotificationCategory.ORDER_ESCALATED);

    private final PatientOrderRepository orders;

    public OrderCondition(PatientOrderRepository orders) {
        this.orders = orders;
    }

    @Override
    public Set<NotificationCategory> categories() {
        Set<NotificationCategory> all = EnumSet.copyOf(PRISM_TO_PREPARE);
        all.add(NotificationCategory.ORDER_BLOCKED);
        all.add(NotificationCategory.ORDER_READY_FOR_BMS);

        return all;
    }

    @Override
    public Map<Long, ResolutionReason> ended(List<NotificationEntity> active) {
        Map<Long, ResolutionReason> ended = new HashMap<>();
        Map<Long, PatientOrderEntity> byId = orders.findAllById(active.stream().map(n -> ConditionCheck.idAt(n, 1))
                        .filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(PatientOrderEntity::getId, Function.identity()));

        for (NotificationEntity n : active) {
            Long orderId = ConditionCheck.idAt(n, 1);

            if (orderId == null) {
                continue;
            }

            PatientOrderEntity order = byId.get(orderId);

            if (order == null) {
                ended.put(n.getId(), ResolutionReason.CONDITION_ENDED);
                continue;
            }

            OrderStatus status = order.getStatus();
            boolean holds;

            if (PRISM_TO_PREPARE.contains(n.getCategory())) {
                holds = status == OrderStatus.REQUESTED || status == OrderStatus.IN_PROGRESS || status == OrderStatus.BLOCKED;
            } else if (n.getCategory() == NotificationCategory.ORDER_BLOCKED) {
                holds = status == OrderStatus.BLOCKED;
            } else {
                holds = status == OrderStatus.READY_FOR_BMS;
            }

            if (!holds) {
                ended.put(n.getId(), reason(status));
            }
        }

        return ended;
    }

    private static ResolutionReason reason(OrderStatus status) {
        return switch (status) {
            case READY_FOR_BMS -> ResolutionReason.ORDER_READY;
            case COMPLETED -> ResolutionReason.ORDER_COMPLETED;
            case CANCELLED -> ResolutionReason.ORDER_CANCELLED;
            default -> ResolutionReason.ORDER_UNBLOCKED;
        };
    }
}
