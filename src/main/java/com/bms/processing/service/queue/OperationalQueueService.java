package com.bms.processing.service.queue;

import com.bms.processing.service.queue.QueueModel.Provider;
import com.bms.processing.service.queue.QueueModel.Snapshot;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * The unified operational overview: one snapshot per queue, built by independent providers over the records that
 * already exist (studies, tasks, SLA, issues, ...). A provider the caller may not use is left out instead of failing the
 * page, and a provider that breaks is reported by exception type and skipped, so one bad queue never hides the others.
 */
@Service
public class OperationalQueueService {

    private static final Logger log = LoggerFactory.getLogger(OperationalQueueService.class);

    private final ObjectProvider<Provider> providers;

    public OperationalQueueService(ObjectProvider<Provider> providers) {
        this.providers = providers;
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<Snapshot> snapshots() {
        List<Snapshot> result = new ArrayList<>();

        providers.orderedStream().forEach(provider -> {
            try {
                result.add(provider.snapshot());
            } catch (AccessDeniedException ex) {
                // the signed-in user may not see this queue
            } catch (RuntimeException ex) {
                log.warn("Queue {} failed: {}", provider.key(), ex.getClass().getSimpleName());
            }
        });

        return result;
    }
}
