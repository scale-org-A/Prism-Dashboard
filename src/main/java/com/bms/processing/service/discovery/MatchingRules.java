package com.bms.processing.service.discovery;

import com.bms.processing.entity.StudyMatchingRuleEntity;

/** The tunable part of study matching, detached from persistence so the matcher stays a pure function. */
public record MatchingRules(
        int weightPatientId,
        int weightAccession,
        int weightBirthDate,
        int weightName,
        int weightSex,
        int weightStudyDate,
        int weightSite,
        int autoThreshold,
        int reviewThreshold,
        int margin,
        int dateWindowDays
) {

    public static MatchingRules defaults() {
        return from(new StudyMatchingRuleEntity());
    }

    public static MatchingRules from(StudyMatchingRuleEntity entity) {
        return new MatchingRules(
                entity.getWeightPatientId(), entity.getWeightAccession(), entity.getWeightBirthDate(),
                entity.getWeightName(), entity.getWeightSex(), entity.getWeightStudyDate(), entity.getWeightSite(),
                entity.getAutoThreshold(), entity.getReviewThreshold(), entity.getMargin(),
                entity.getDateWindowDays());
    }
}
