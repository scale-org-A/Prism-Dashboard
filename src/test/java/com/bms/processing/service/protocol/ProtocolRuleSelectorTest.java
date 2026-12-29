package com.bms.processing.service.protocol;

import com.bms.processing.entity.ProtocolRuleEntity;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolRuleSelectorTest {

    private static ProtocolRuleEntity rule(long id, String name, String site, String modality, String description) {
        ProtocolRuleEntity r = new ProtocolRuleEntity();
        ReflectionTestUtils.setField(r, "id", id);
        r.setName(name);
        r.setSiteName(site);
        r.setModality(modality);
        r.setStudyDescriptionPattern(description);

        return r;
    }

    private static Optional<ProtocolRuleEntity> pick(List<ProtocolRuleEntity> rules, String site, String modalities, String description) {
        return ProtocolRuleSelector.select(rules, site, modalities, description);
    }

    @Test
    void aRuleWithNoRestrictionsAppliesToEverything() {
        assertEquals("any", pick(List.of(rule(1, "any", null, null, null)), null, null, null).orElseThrow().getName());
    }

    @Test
    void theMostSpecificApplicableRuleWins() {
        List<ProtocolRuleEntity> rules = List.of(
                rule(1, "global", null, null, null),
                rule(2, "modality", null, "MR", null),
                rule(3, "description", null, null, "MRI BRAIN*"),
                rule(4, "site", "Main", null, null));

        assertEquals("site", pick(rules, "Main", "MR", "MRI BRAIN").orElseThrow().getName(), "a site rule beats the rest");
        assertEquals("description", pick(rules, "Other", "MR", "MRI BRAIN W/O").orElseThrow().getName(), "a description beats a modality");
        assertEquals("modality", pick(rules, "Other", "MR", "KNEE").orElseThrow().getName());
        assertEquals("global", pick(rules, "Other", "CT", "KNEE").orElseThrow().getName());
    }

    @Test
    void whatCannotBeConfirmedMeansTheRuleDoesNotApply() {
        List<ProtocolRuleEntity> restricted = List.of(
                rule(1, "site", "Main", null, null),
                rule(2, "modality", null, "MR", null),
                rule(3, "description", null, null, "MRI*"));

        assertTrue(pick(List.of(restricted.get(0)), null, "MR", "MRI").isEmpty(), "unknown site");
        assertTrue(pick(List.of(restricted.get(1)), "Main", null, "MRI").isEmpty(), "no modality reported");
        assertTrue(pick(List.of(restricted.get(2)), "Main", "MR", null).isEmpty(), "no description reported");
    }

    @Test
    void siteMatchingIgnoresCaseAndSpaces() {
        assertTrue(pick(List.of(rule(1, "site", " main ", null, null)), "MAIN", null, null).isPresent());
    }

    @Test
    void aStudyWithSeveralModalitiesMatchesAnyOfThem() {
        ProtocolRuleEntity mr = rule(1, "mr", null, "mr", null);

        assertTrue(pick(List.of(mr), null, "SR,MR", null).isPresent());
        assertTrue(pick(List.of(mr), null, "SR\\MR", null).isPresent(), "DICOM's backslash separator");
        assertTrue(pick(List.of(mr), null, "CT,SR", null).isEmpty());
    }

    @Test
    void disabledRulesAreIgnored() {
        ProtocolRuleEntity off = rule(1, "off", null, null, null);
        off.setEnabled(false);

        assertTrue(pick(List.of(off), null, null, null).isEmpty());
    }

    @Test
    void anEqualSpecificityIsBrokenByTheLowestIdSoTheChoiceNeverChanges() {
        List<ProtocolRuleEntity> rules = List.of(rule(7, "later", "Main", null, null), rule(3, "earlier", "Main", null, null), rule(5, "middle", "Main", null, null));

        assertEquals("earlier", pick(rules, "Main", null, null).orElseThrow().getName());
    }

    @Test
    void noRulesMeansNoChoice() {
        assertTrue(pick(List.of(), "Main", "MR", "x").isEmpty());
    }

    @Test
    void aRuleIsDescribedInWords() {
        assertEquals("all sites", ProtocolRuleSelector.describe(rule(1, "r", null, null, null)));
        assertEquals("site Main, modality MR, study description like \"MRI*\"", ProtocolRuleSelector.describe(rule(1, "r", "Main", "mr", "MRI*")));
    }
}
