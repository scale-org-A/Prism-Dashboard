package com.bms.processing.service.notification;

import com.bms.processing.entity.NotificationPreferenceEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.repository.NotificationPreferenceRepository;
import com.bms.processing.service.CurrentUserService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Each person chooses, per category, whether to see it in the app and whether to also get an email. Defaults: in-app on,
 * email off. CRITICAL notifications always appear in the app whatever is chosen (see NotificationPublisher). Preferences
 * change only what the signed-in person receives; they never affect anyone else or what a person is allowed to see.
 */
@Service
public class NotificationPreferenceService {

    public record Preference(NotificationCategory category, boolean inApp, boolean email) {
    }

    private final NotificationPreferenceRepository repository;
    private final CurrentUserService currentUser;

    public NotificationPreferenceService(NotificationPreferenceRepository repository, CurrentUserService currentUser) {
        this.repository = repository;
        this.currentUser = currentUser;
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<Preference> mine() {
        Map<NotificationCategory, NotificationPreferenceEntity> saved = repository.findByUserId(currentUser.getActorId()).stream()
                .collect(Collectors.toMap(NotificationPreferenceEntity::getCategory, Function.identity()));

        List<Preference> result = new ArrayList<>();

        for (NotificationCategory category : NotificationCategory.values()) {
            NotificationPreferenceEntity p = saved.get(category);
            result.add(new Preference(category, p == null || p.isInApp(), p != null && p.isEmail()));
        }

        return result;
    }

    @Transactional
    @PreAuthorize("@access.canReadOperations(authentication)")
    public void save(NotificationCategory category, boolean inApp, boolean email) {
        if (category == null) {
            throw new IllegalArgumentException("A category is required.");
        }

        NotificationPreferenceEntity p = repository.findByUserIdAndCategory(currentUser.getActorId(), category)
                .orElseGet(NotificationPreferenceEntity::new);

        p.setUserId(currentUser.getActorId());
        p.setCategory(category);
        p.setInApp(inApp);
        p.setEmail(email);

        repository.save(p);
    }
}
