package com.bms.processing.service.sla;

import com.bms.processing.entity.BusinessCalendarEntity;
import com.bms.processing.entity.BusinessCalendarHolidayEntity;
import com.bms.processing.entity.SlaPolicyEntity;
import com.bms.processing.model.ClockMode;
import com.bms.processing.model.SlaStage;
import com.bms.processing.repository.BusinessCalendarHolidayRepository;
import com.bms.processing.repository.BusinessCalendarRepository;
import com.bms.processing.repository.SlaPolicyRepository;
import com.bms.processing.service.AuditEventService;
import com.bms.processing.service.CurrentUserService;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * SLA policies and business calendars.
 *
 * <ul>
 *   <li>Reading: anyone who can read cases.</li>
 *   <li>A GLOBAL policy (no site, no organization) affects every case, so only a SYSTEM_ADMIN may create, change, move
 *       or delete it. Site- and organization-scoped policies need ADMIN or SYSTEM_ADMIN. When a change touches both
 *       the old and the new scope, the stricter rule applies, so a global policy cannot be narrowed (or a scoped one widened)
 *       by someone who may not manage global ones.</li>
 *   <li>Business calendars are shared by every site: SYSTEM_ADMIN only.</li>
 *   <li>Every change is audited.</li>
 * </ul>
 */
@Service
public class SlaConfigurationService {

    private final SlaPolicyRepository policies;
    private final BusinessCalendarRepository calendars;
    private final BusinessCalendarHolidayRepository holidays;
    private final CurrentUserService currentUser;
    private final AuditEventService audit;
    private final Clock clock;

    public SlaConfigurationService(
            SlaPolicyRepository policies,
            BusinessCalendarRepository calendars,
            BusinessCalendarHolidayRepository holidays,
            CurrentUserService currentUser,
            AuditEventService audit,
            Clock clock
    ) {
        this.policies = policies;
        this.calendars = calendars;
        this.holidays = holidays;
        this.currentUser = currentUser;
        this.audit = audit;
        this.clock = clock;
    }

    // ------------------------------------------------------------------ reading

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<SlaPolicyEntity> findPolicies() {
        return policies.findAllByOrderByStageAscNameAsc();
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<BusinessCalendarEntity> findCalendars() {
        return calendars.findAll();
    }

    @PreAuthorize("@access.canReadOperations(authentication)")
    public List<BusinessCalendarHolidayEntity> holidaysOf(Long calendarId) {
        return holidays.findByCalendarIdOrderByHolidayDateAsc(calendarId);
    }

    // ------------------------------------------------------------------ policies

    @Transactional
    @PreAuthorize("@access.canAdminister(authentication)")
    public SlaPolicyEntity savePolicy(SlaPolicyEntity policy) {
        List<String> problems = policyProblems(policy);

        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", problems));
        }

        Optional<SlaPolicyEntity> before = policy.getId() == null ? Optional.empty() : policies.findById(policy.getId());

        requireScopeRight(policy.isGlobal() || before.map(SlaPolicyEntity::isGlobal).orElse(false));

        normalize(policy);
        policy.setUpdatedBy(currentUser.getUsername());
        policy.setUpdatedAt(clock.instant());

        try {
            SlaPolicyEntity saved = policies.saveAndFlush(policy);

            audit.logEvent(null, "CONFIG_CHANGED", "SLA policy '" + saved.getName() + "' " + (before.isPresent() ? "updated" : "created")
                    + " (" + saved.getStage() + ", " + saved.getTargetMinutes() + " min, " + saved.getClockMode() + ")",
                    null, null, currentUser.getUsername(), false);

            return saved;
        } catch (DataIntegrityViolationException ex) {
            throw new IllegalArgumentException("An enabled policy already exists for this stage, vendor, site and organization.");
        }
    }

    @Transactional
    @PreAuthorize("@access.canAdminister(authentication)")
    public void deletePolicy(Long id) {
        SlaPolicyEntity policy = policies.findById(id).orElseThrow(() -> new IllegalArgumentException("Policy not found."));

        requireScopeRight(policy.isGlobal());
        policies.delete(policy);

        audit.logEvent(null, "CONFIG_CHANGED", "SLA policy '" + policy.getName() + "' deleted", null, null, currentUser.getUsername(), false);
    }

    List<String> policyProblems(SlaPolicyEntity p) {
        List<String> problems = new ArrayList<>();

        if (p.getName() == null || p.getName().isBlank()) {
            problems.add("A name is required.");
        }

        if (p.getStage() == null) {
            problems.add("A stage is required.");
        }

        if (p.getTargetMinutes() < 1 || p.getTargetMinutes() > 60 * 24 * 365) {
            problems.add("The target must be between 1 minute and one year.");
        }

        if (p.getWarningPercent() < 1 || p.getWarningPercent() > 100) {
            problems.add("The warning threshold must be between 1 and 100 percent.");
        }

        if (p.getVendor() != null && p.getStage() != SlaStage.THIRD_PARTY) {
            problems.add("A vendor applies only to THIRD_PARTY targets.");
        }

        if (p.getClockMode() == ClockMode.BUSINESS) {
            if (p.getCalendarId() == null || calendars.findById(p.getCalendarId()).filter(BusinessCalendarEntity::isActive).isEmpty()) {
                problems.add("A target measured in working time needs an active business calendar.");
            }
        } else if (p.getCalendarId() != null) {
            p.setCalendarId(null);
        }

        return problems;
    }

    private void requireScopeRight(boolean touchesGlobal) {
        if (touchesGlobal && !currentUser.isSystemAdmin()) {
            throw new AccessDeniedException("Global SLA policies can only be managed by a system administrator.");
        }
    }

    private static void normalize(SlaPolicyEntity p) {
        p.setName(p.getName().trim());
        p.setSiteName(p.getSiteName() == null || p.getSiteName().isBlank() ? null : p.getSiteName().trim());
        p.setOrganization(p.getOrganization() == null || p.getOrganization().isBlank() ? null : p.getOrganization().trim().toUpperCase());
    }

    // ------------------------------------------------------------------ calendars

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public BusinessCalendarEntity saveCalendar(BusinessCalendarEntity calendar) {
        List<String> problems = CalendarFactory.problems(calendar);

        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", problems));
        }

        calendar.setName(calendar.getName().trim());
        BusinessCalendarEntity saved = calendars.save(calendar);

        audit.logEvent(null, "CONFIG_CHANGED", "Business calendar '" + saved.getName() + "' saved", null, null, currentUser.getUsername(), false);

        return saved;
    }

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public BusinessCalendarHolidayEntity addHoliday(Long calendarId, LocalDate date, String name) {
        if (date == null || calendars.findById(calendarId).isEmpty()) {
            throw new IllegalArgumentException("A calendar and a date are required.");
        }

        boolean exists = holidays.findByCalendarIdOrderByHolidayDateAsc(calendarId).stream().anyMatch(h -> h.getHolidayDate().equals(date));

        if (exists) {
            throw new IllegalArgumentException("That date is already a holiday.");
        }

        BusinessCalendarHolidayEntity h = new BusinessCalendarHolidayEntity();
        h.setCalendarId(calendarId);
        h.setHolidayDate(date);
        h.setName(name == null || name.isBlank() ? null : name.trim());

        audit.logEvent(null, "CONFIG_CHANGED", "Holiday added to business calendar #" + calendarId, null, null, currentUser.getUsername(), false);

        return holidays.save(h);
    }

    @Transactional
    @PreAuthorize("@access.isSystemAdmin(authentication)")
    public void removeHoliday(Long holidayId) {
        holidays.deleteById(holidayId);
        audit.logEvent(null, "CONFIG_CHANGED", "Holiday removed from a business calendar", null, null, currentUser.getUsername(), false);
    }
}
