package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.SiteEntity;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.repository.SiteRepository;
import com.bms.processing.entity.StudyMatchingRuleEntity;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.StudyMatchingRuleRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import com.bms.processing.service.discovery.StudyDiscoveryService.PollOutcome;
import com.bms.processing.service.discovery.StudyDiscoveryService.ProbeResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.util.List;
import java.util.Optional;

/**
 * Configuration of study discovery: archive endpoints and matching rules. SYSTEM_ADMIN only, enforced here and not
 * only in the screen. Every change is audited by name; the audit text never contains URLs or credential names.
 */
@Service
public class DiscoveryEndpointService {

    private final DicomDiscoveryEndpointRepository endpoints;
    private final StudyMatchingRuleRepository rules;
    private final DicomConfigRepository dicomConfigs;
    private final SiteRepository sites;
    private final StudyDiscoveryService discovery;
    private final AuditEventService audit;
    private final CurrentUserService currentUser;
    private final Clock clock;

    public DiscoveryEndpointService(
            DicomDiscoveryEndpointRepository endpoints,
            StudyMatchingRuleRepository rules,
            DicomConfigRepository dicomConfigs,
            SiteRepository sites,
            StudyDiscoveryService discovery,
            AuditEventService audit,
            CurrentUserService currentUser,
            Clock clock
    ) {
        this.endpoints = endpoints;
        this.rules = rules;
        this.dicomConfigs = dicomConfigs;
        this.sites = sites;
        this.discovery = discovery;
        this.audit = audit;
        this.currentUser = currentUser;
        this.clock = clock;
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<DicomDiscoveryEndpointEntity> findAll() {
        return endpoints.findAllByOrderByNameAsc();
    }

    /** Choices for the configuration form. The DICOM configuration list is read here because SYSTEM_ADMIN alone may not edit cases. */
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<DicomConfigEntity> dicomConfigurations() {
        return dicomConfigs.findAll();
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<String> siteNames() {
        return sites.findAll().stream().map(SiteEntity::getFacilityName).filter(n -> n != null && !n.isBlank()).sorted().toList();
    }

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public Optional<DicomDiscoveryEndpointEntity> get(Long id) {
        return endpoints.findById(id);
    }

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public DicomDiscoveryEndpointEntity save(DicomDiscoveryEndpointEntity endpoint) {
        DiscoveryEndpointValidator.validateOrThrow(endpoint);

        boolean isNew = endpoint.getId() == null;
        boolean wasEnabled = !isNew && endpoints.findById(endpoint.getId()).map(DicomDiscoveryEndpointEntity::isEnabled).orElse(false);

        endpoint.setName(endpoint.getName().trim());
        endpoint.setUpdatedBy(currentUser.getUsername());
        endpoint.setUpdatedAt(clock.instant());

        if (isNew) {
            endpoint.setCreatedAt(clock.instant());
        }

        if (endpoint.isEnabled() && !wasEnabled) {
            // A fresh start: poll soon, forget old failures.
            endpoint.setNextPollAt(null);
            endpoint.setConsecutiveFailures(0);
            endpoint.setLastErrorType(null);
        }

        DicomDiscoveryEndpointEntity saved = endpoints.save(endpoint);

        audit.logEvent(null, "CONFIG_CHANGED",
                "Discovery endpoint '" + saved.getName() + "' " + (isNew ? "created" : "updated")
                        + (saved.isEnabled() ? " (enabled)" : " (disabled)")
                        + (saved.isAutoCreateCases() ? ", creates Upcoming cases" : ", does not create cases"),
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    /** The same checks as saving, without saving: lets the screen show problems before the user commits. */
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public List<String> validate(DicomDiscoveryEndpointEntity endpoint) {
        return DiscoveryEndpointValidator.problems(endpoint);
    }

    /** Runs one poll now, ignoring the schedule (but not the enabled flag). */
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public PollOutcome pollNow(Long endpointId) {
        audit.logEvent(null, "CONFIG_CHANGED", "Manual discovery poll requested for endpoint #" + endpointId, null, null,
                currentUser.getUsername(), false);

        return discovery.pollEndpoint(endpointId);
    }

    /** Read-only reachability check: asks for at most one study and stores nothing. */
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public ProbeResult testConnection(DicomDiscoveryEndpointEntity endpoint) {
        List<String> problems = DiscoveryEndpointValidator.problems(endpoint);

        if (!problems.isEmpty()) {
            return new ProbeResult(false, String.join(" ", problems));
        }

        return discovery.probe(endpoint);
    }

    // ------------------------------------------------------------------ matching rules

    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public StudyMatchingRuleEntity matchingRules(Long endpointId) {
        Optional<StudyMatchingRuleEntity> specific = endpointId == null
                ? Optional.empty() : rules.findFirstByEndpointId(endpointId);

        return specific.or(rules::findFirstByEndpointIdIsNull).orElseGet(StudyMatchingRuleEntity::new);
    }

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public StudyMatchingRuleEntity saveMatchingRules(StudyMatchingRuleEntity rule) {
        for (int weight : new int[] {rule.getWeightPatientId(), rule.getWeightAccession(), rule.getWeightBirthDate(),
                rule.getWeightName(), rule.getWeightSex(), rule.getWeightStudyDate(), rule.getWeightSite()}) {
            if (weight < 0 || weight > 100) {
                throw new IllegalArgumentException("Weights must be between 0 and 100.");
            }
        }

        if (rule.getAutoThreshold() < 1 || rule.getAutoThreshold() > 100
                || rule.getReviewThreshold() < 1 || rule.getReviewThreshold() > rule.getAutoThreshold()) {
            throw new IllegalArgumentException("Thresholds must be between 1 and 100, and the review threshold cannot exceed the automatic one.");
        }

        if (rule.getMargin() < 0 || rule.getMargin() > 100 || rule.getDateWindowDays() < 0 || rule.getDateWindowDays() > 365) {
            throw new IllegalArgumentException("The margin must be 0-100 and the date window 0-365 days.");
        }

        StudyMatchingRuleEntity target = rule.getId() != null ? rule : (rule.getEndpointId() == null
                ? rules.findFirstByEndpointIdIsNull() : rules.findFirstByEndpointId(rule.getEndpointId())).orElse(rule);

        if (target != rule) {
            copy(rule, target);
        }

        target.setUpdatedBy(currentUser.getUsername());
        target.setUpdatedAt(clock.instant());

        StudyMatchingRuleEntity saved = rules.save(target);

        audit.logEvent(null, "CONFIG_CHANGED", "Study matching rules "
                + (saved.getEndpointId() == null ? "(default)" : "for endpoint #" + saved.getEndpointId()) + " updated",
                null, null, currentUser.getUsername(), false);

        return saved;
    }

    private static void copy(StudyMatchingRuleEntity from, StudyMatchingRuleEntity to) {
        to.setWeightPatientId(from.getWeightPatientId());
        to.setWeightAccession(from.getWeightAccession());
        to.setWeightBirthDate(from.getWeightBirthDate());
        to.setWeightName(from.getWeightName());
        to.setWeightSex(from.getWeightSex());
        to.setWeightStudyDate(from.getWeightStudyDate());
        to.setWeightSite(from.getWeightSite());
        to.setAutoThreshold(from.getAutoThreshold());
        to.setReviewThreshold(from.getReviewThreshold());
        to.setMargin(from.getMargin());
        to.setDateWindowDays(from.getDateWindowDays());
    }
}
