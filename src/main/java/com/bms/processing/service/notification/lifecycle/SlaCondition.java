package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.service.SystemSecurity;
import com.bms.processing.service.notification.SlaNotificationJob;
import com.bms.processing.service.sla.SlaDashboardService;
import com.bms.processing.service.sla.SlaDashboardService.DashboardFilter;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * "A case has exceeded its SLA target" applies while the SLA dashboard still lists that exact stage, vendor, policy and
 * deadline as overdue. When the case leaves the stage, meets the target late or gets a new deadline, the alert has ended.
 * The dashboard is only built when there is an active SLA alert to judge.
 */
@Component
public class SlaCondition implements ConditionCheck {

    private final SlaDashboardService dashboard;

    public SlaCondition(SlaDashboardService dashboard) {
        this.dashboard = dashboard;
    }

    @Override
    public Set<NotificationCategory> categories() {
        return Set.of(NotificationCategory.SLA_EXCEEDED);
    }

    @Override
    public Map<Long, ResolutionReason> ended(List<NotificationEntity> active) {
        Map<Long, ResolutionReason> ended = new HashMap<>();

        if (active.isEmpty()) {
            return ended;
        }

        Set<String> overdueNow = new HashSet<>();

        SystemSecurity.run(() -> dashboard.build(DashboardFilter.all())).overdue()
                .forEach(item -> overdueNow.add(SlaNotificationJob.keyOf(item)));

        for (NotificationEntity n : active) {
            if (n.getDedupeKey() != null && !overdueNow.contains(n.getDedupeKey())) {
                ended.put(n.getId(), ResolutionReason.SLA_CLEARED);
            }
        }

        return ended;
    }
}
