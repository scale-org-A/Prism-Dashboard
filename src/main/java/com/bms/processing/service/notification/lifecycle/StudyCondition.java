package com.bms.processing.service.notification.lifecycle;

import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.entity.NotificationEntity;
import com.bms.processing.entity.ProtocolValidationEntity;
import com.bms.processing.model.NotificationCategory;
import com.bms.processing.model.ResolutionReason;
import com.bms.processing.model.StudyCompleteness;
import com.bms.processing.model.ValidationResult;
import com.bms.processing.repository.DiscoveredStudyRepository;
import com.bms.processing.repository.ProtocolValidationRepository;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Alerts about an incoming study apply while the problem exists:
 * <ul>
 *   <li>an incomplete transfer, until the study is no longer reported incomplete (the missing images arrived or staff attested it)</li>
 *   <li>a demographic mismatch, until the study no longer carries the flag</li>
 *   <li>a failed protocol validation, until the study's latest result for that rule is no longer a failure</li>
 * </ul>
 * Keys are {@code INCSTUDY:studyId:KIND} and {@code PROTO:validationId:fingerprint}. "Needs review" notices are not judged here.
 */
@Component
public class StudyCondition implements ConditionCheck {

    private final DiscoveredStudyRepository studies;
    private final ProtocolValidationRepository validations;

    public StudyCondition(DiscoveredStudyRepository studies, ProtocolValidationRepository validations) {
        this.studies = studies;
        this.validations = validations;
    }

    @Override
    public Set<NotificationCategory> categories() {
        return Set.of(NotificationCategory.INCOMPLETE_TRANSFER, NotificationCategory.DEMOGRAPHIC_MISMATCH,
                NotificationCategory.PROTOCOL_VALIDATION_FAILED, NotificationCategory.STUDY_RECEIVED);
    }

    @Override
    public Map<Long, ResolutionReason> ended(List<NotificationEntity> active) {
        Map<Long, ResolutionReason> ended = new HashMap<>();

        Map<Long, DiscoveredStudyEntity> byStudy = studies.findAllById(active.stream()
                        .filter(n -> n.getCategory() != NotificationCategory.PROTOCOL_VALIDATION_FAILED)
                        .map(n -> ConditionCheck.idAt(n, 1)).filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(DiscoveredStudyEntity::getId, Function.identity()));

        Map<Long, ProtocolValidationEntity> byValidation = validations.findAllById(active.stream()
                        .filter(n -> n.getCategory() == NotificationCategory.PROTOCOL_VALIDATION_FAILED)
                        .map(n -> ConditionCheck.idAt(n, 1)).filter(java.util.Objects::nonNull).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(ProtocolValidationEntity::getId, Function.identity()));

        for (NotificationEntity n : active) {
            Long id = ConditionCheck.idAt(n, 1);

            if (id == null) {
                continue;
            }

            switch (n.getCategory()) {
                case INCOMPLETE_TRANSFER -> {
                    DiscoveredStudyEntity study = byStudy.get(id);

                    if (study == null || study.getCompleteness() != StudyCompleteness.INCOMPLETE) {
                        ended.put(n.getId(), ResolutionReason.DATA_RECEIVED);
                    }
                }
                case DEMOGRAPHIC_MISMATCH -> {
                    DiscoveredStudyEntity study = byStudy.get(id);

                    if (study == null || !study.isDemographicMismatch()) {
                        ended.put(n.getId(), ResolutionReason.CONDITION_ENDED);
                    }
                }
                case PROTOCOL_VALIDATION_FAILED -> {
                    ProtocolValidationEntity validation = byValidation.get(id);

                    if (validation == null || validation.getResult() != ValidationResult.FAIL) {
                        ended.put(n.getId(), ResolutionReason.VALIDATION_PASSED);
                    }
                }
                // 10202026 a study the relay reported is no longer waiting once staff confirmed it or turned it down
                case STUDY_RECEIVED -> {
                    DiscoveredStudyEntity study = byStudy.get(id);

                    if (study == null || study.getReviewStatus().isClosed()) {
                        ended.put(n.getId(), ResolutionReason.CONDITION_ENDED);
                    }
                }
                default -> {
                }
            }
        }

        return ended;
    }
}
