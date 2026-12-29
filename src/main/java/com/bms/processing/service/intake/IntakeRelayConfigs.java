package com.bms.processing.service.intake;

import com.bms.processing.entity.IntakeRelayConfigEntity;
import com.bms.processing.repository.IntakeRelayConfigRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;

/**
 * 10202026 Reads the relay's single configuration row, making it (switched off) the first time it is asked for: the migration creates no
 * row, so a fresh installation has a relay that is off until a system administrator says otherwise. Internal; people change the settings
 * through {@link IntakeRelayAdminService}.
 */
@Component
public class IntakeRelayConfigs {

    private final IntakeRelayConfigRepository repository;
    private final Clock clock;

    public IntakeRelayConfigs(IntakeRelayConfigRepository repository, Clock clock) {
        this.repository = repository;
        this.clock = clock;
    }

    @Transactional
    public IntakeRelayConfigEntity get() {
        return repository.findById(IntakeRelayConfigEntity.ID).orElseGet(() -> {
            IntakeRelayConfigEntity fresh = new IntakeRelayConfigEntity();
            fresh.setUpdatedAt(clock.instant());

            return repository.saveAndFlush(fresh);
        });
    }
}
