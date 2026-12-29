package com.bms.processing.service.protocol;

import com.bms.processing.entity.ProtocolRuleEntity;

import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Optional;

/**
 * Chooses the one rule that applies to a study. A rule applies only when everything it restricts can be confirmed: a rule
 * for a site does not apply to a study whose site is unknown, one for a modality does not apply when the study reported no
 * modality, and so on. Of the applicable rules the most specific wins (site, then study description, then modality), and
 * the lowest id breaks a tie, so the choice is predictable and the same every time.
 */
public final class ProtocolRuleSelector {

    private ProtocolRuleSelector() {
    }

    public static Optional<ProtocolRuleEntity> select(List<ProtocolRuleEntity> rules, String siteName, String modalities, String studyDescription) {
        return rules.stream()
                .filter(ProtocolRuleEntity::isEnabled)
                .filter(rule -> applies(rule, siteName, modalities, studyDescription))
                .max(Comparator.comparingInt(ProtocolRuleSelector::specificity)
                        .thenComparing(Comparator.comparing(ProtocolRuleEntity::getId, Comparator.nullsLast(Comparator.<Long>naturalOrder())).reversed()));
    }

    static boolean applies(ProtocolRuleEntity rule, String siteName, String modalities, String studyDescription) {
        if (present(rule.getSiteName()) && (siteName == null || !rule.getSiteName().trim().equalsIgnoreCase(siteName.trim()))) {
            return false;
        }

        if (present(rule.getModality())) {
            if (modalities == null || Arrays.stream(modalities.split("[,\\\\]")).noneMatch(m -> m.trim().equalsIgnoreCase(rule.getModality().trim()))) {
                return false;
            }
        }

        if (present(rule.getStudyDescriptionPattern()) && !Wildcard.matches(rule.getStudyDescriptionPattern(), studyDescription)) {
            return false;
        }

        return true;
    }

    static int specificity(ProtocolRuleEntity rule) {
        return (present(rule.getSiteName()) ? 4 : 0) + (present(rule.getStudyDescriptionPattern()) ? 2 : 0) + (present(rule.getModality()) ? 1 : 0);
    }

    private static boolean present(String value) {
        return value != null && !value.isBlank();
    }

    /** For messages: which restrictions a rule has, in words. */
    public static String describe(ProtocolRuleEntity rule) {
        StringBuilder text = new StringBuilder();

        text.append(present(rule.getSiteName()) ? "site " + rule.getSiteName() : "all sites");

        if (present(rule.getModality())) {
            text.append(", modality ").append(rule.getModality().toUpperCase(Locale.ROOT));
        }

        if (present(rule.getStudyDescriptionPattern())) {
            text.append(", study description like \"").append(rule.getStudyDescriptionPattern()).append('"');
        }

        return text.toString();
    }
}
