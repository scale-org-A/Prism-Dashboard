package com.bms.processing.service.protocol;

import com.bms.processing.entity.ProtocolRequirementEntity;
import com.bms.processing.entity.ProtocolRuleEntity;
import com.bms.processing.repository.ProtocolRequirementRepository;
import com.bms.processing.repository.ProtocolRuleRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Protocol rules and their requirements. Reading is open to anyone who can read patient work; changing needs an
 * administrator. A rule that applies to a single site may be managed by an ADMIN; a rule that applies to every site
 * (no site set) only by a SYSTEM_ADMIN, because it changes how studies at every site are judged. An ADMIN also cannot
 * narrow a global rule to a site or delete it, which would be a way around that.
 *
 * Every change raises the rule's version and update time, so stored results say which version produced them and the
 * background job judges affected studies again.
 */
@Service
public class ProtocolRuleService {

    private static final Pattern MODALITY = Pattern.compile("^[A-Za-z]{1,16}$");

    private final ProtocolRuleRepository rules;
    private final ProtocolRequirementRepository requirements;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public ProtocolRuleService(
            ProtocolRuleRepository rules,
            ProtocolRequirementRepository requirements,
            AuditEventService audit,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.rules = rules;
        this.requirements = requirements;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<ProtocolRuleEntity> rules() {
        return rules.findAllByOrderByNameAscIdAsc();
    }

    @PreAuthorize("@access.canRead(authentication)")
    public List<ProtocolRequirementEntity> requirements(Long ruleId) {
        return requirements.findByRuleIdOrderByPositionAscIdAsc(ruleId);
    }

    @Transactional
    @PreAuthorize("@access.canAdminister(authentication)")
    public ProtocolRuleEntity saveRule(ProtocolRuleEntity rule) {
        String name = rule.getName() == null ? "" : rule.getName().trim();

        if (name.isEmpty() || name.length() > 120) {
            throw new IllegalArgumentException("A name of up to 120 characters is required.");
        }

        boolean isNew = rule.getId() == null;
        ProtocolRuleEntity before = isNew ? null : rules.findById(rule.getId()).orElseThrow(() -> new IllegalArgumentException("Rule not found."));

        // the same entity instance may be edited in a form: judge the stored scope, not the edited one, as well as the new one
        if (before != null) {
            requireScope(blankToNull(before.getSiteName()));
        }

        String site = blankToNull(rule.getSiteName());
        requireScope(site);

        String modality = blankToNull(rule.getModality());

        if (modality != null && !MODALITY.matcher(modality).matches()) {
            throw new IllegalArgumentException("A modality is letters only, for example MR or CT.");
        }

        String description = blankToNull(rule.getStudyDescriptionPattern());

        if (description != null && description.length() > 200) {
            throw new IllegalArgumentException("The study description pattern is too long (200 characters at most).");
        }

        if (rule.getMinSeries() != null && rule.getMinSeries() < 0 || rule.getMaxSeries() != null && rule.getMaxSeries() < 0) {
            throw new IllegalArgumentException("Series counts cannot be negative.");
        }

        if (rule.getMinSeries() != null && rule.getMaxSeries() != null && rule.getMinSeries() > rule.getMaxSeries()) {
            throw new IllegalArgumentException("The minimum number of series cannot exceed the maximum.");
        }

        rule.setName(name);
        rule.setSiteName(site);
        rule.setModality(modality == null ? null : modality.toUpperCase(Locale.ROOT));
        rule.setStudyDescriptionPattern(description);
        rule.setUpdatedAt(clock.instant());
        rule.setUpdatedBy(currentUser.getUsername());

        if (isNew) {
            rule.setCreatedAt(clock.instant());
            rule.setCreatedBy(currentUser.getUsername());
            rule.setVersion(1);
        } else {
            rule.setCreatedAt(before.getCreatedAt());
            rule.setCreatedBy(before.getCreatedBy());
            rule.setVersion(before.getVersion() + 1);
        }

        ProtocolRuleEntity saved = rules.save(rule);
        audit.logEvent(null, "CONFIG_CHANGED", "Protocol rule '" + saved.getName() + "' saved (version " + saved.getVersion() + ")",
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canAdminister(authentication)")
    public void deleteRule(Long id) {
        ProtocolRuleEntity rule = rules.findById(id).orElseThrow(() -> new IllegalArgumentException("Rule not found."));

        requireScope(blankToNull(rule.getSiteName()));
        requirements.deleteByRuleId(id);
        rules.delete(rule);
        audit.logEvent(null, "CONFIG_CHANGED", "Protocol rule '" + rule.getName() + "' deleted", null, null, currentUser.getUsername(), false);
    }

    @Transactional
    @PreAuthorize("@access.canAdminister(authentication)")
    public ProtocolRequirementEntity saveRequirement(ProtocolRequirementEntity requirement) {
        ProtocolRuleEntity rule = rules.findById(requirement.getRuleId()).orElseThrow(() -> new IllegalArgumentException("Rule not found."));
        requireScope(blankToNull(rule.getSiteName()));

        String name = requirement.getName() == null ? "" : requirement.getName().trim();
        String pattern = requirement.getPattern() == null ? "" : requirement.getPattern().trim();

        if (name.isEmpty() || name.length() > 120) {
            throw new IllegalArgumentException("A name of up to 120 characters is required.");
        }

        if (pattern.isEmpty() || pattern.length() > 200) {
            throw new IllegalArgumentException("A pattern of up to 200 characters is required (use * and ? as wildcards).");
        }

        if (requirement.getAttribute() == null || requirement.getSeverity() == null) {
            throw new IllegalArgumentException("An attribute and a severity are required.");
        }

        if (requirement.getMinCount() < 0) {
            throw new IllegalArgumentException("The minimum count cannot be negative.");
        }

        if (requirement.getMaxCount() != null && requirement.getMaxCount() < requirement.getMinCount()) {
            throw new IllegalArgumentException("The maximum count cannot be below the minimum.");
        }

        if (requirement.getId() != null) {
            ProtocolRequirementEntity stored = requirements.findById(requirement.getId())
                    .orElseThrow(() -> new IllegalArgumentException("Requirement not found."));

            if (!stored.getRuleId().equals(requirement.getRuleId())) {
                throw new IllegalArgumentException("A requirement cannot be moved to another rule.");
            }
        }

        requirement.setName(name);
        requirement.setPattern(pattern);

        ProtocolRequirementEntity saved = requirements.save(requirement);
        touch(rule, "requirement '" + saved.getName() + "' saved");

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.canAdminister(authentication)")
    public void deleteRequirement(Long id) {
        ProtocolRequirementEntity requirement = requirements.findById(id).orElseThrow(() -> new IllegalArgumentException("Requirement not found."));
        ProtocolRuleEntity rule = rules.findById(requirement.getRuleId()).orElseThrow(() -> new IllegalArgumentException("Rule not found."));

        requireScope(blankToNull(rule.getSiteName()));
        requirements.delete(requirement);
        touch(rule, "requirement '" + requirement.getName() + "' removed");
    }

    private void touch(ProtocolRuleEntity rule, String what) {
        rule.setVersion(rule.getVersion() + 1);
        rule.setUpdatedAt(clock.instant());
        rule.setUpdatedBy(currentUser.getUsername());
        rules.save(rule);
        audit.logEvent(null, "CONFIG_CHANGED", "Protocol rule '" + rule.getName() + "': " + what + " (now version " + rule.getVersion() + ")",
                null, null, currentUser.getUsername(), false);
    }

    private void requireScope(String site) {
        if (site == null && !currentUser.isSystemAdmin()) {
            throw new AccessDeniedException("Only a system administrator may change a rule that applies to every site.");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
