package com.bms.processing.service.notification.lifecycle;

import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;

/**
 * The notification lifecycle beans for a {@code @DataJpaTest} slice: the reconciler, the resolver and every condition check.
 * A slice that imports it also needs {@code CaseTurnaroundService} and {@code SlaDashboardService} (real or mocked), which the
 * turnaround and SLA checks read.
 */
@TestConfiguration
@Import({NotificationReconciler.class, NotificationResolver.class, TurnaroundCondition.class, SlaCondition.class, IssueCondition.class,
        VendorCondition.class, OrderCondition.class, StudyCondition.class, TaskCondition.class})
public class LifecycleTestConfig {
}
