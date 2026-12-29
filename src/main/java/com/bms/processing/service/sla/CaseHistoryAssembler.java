package com.bms.processing.service.sla;

import com.bms.processing.entity.AuditEventEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseStatusEventEntity;
import com.bms.processing.entity.VendorStatusEventEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseStatusEventRepository;
import com.bms.processing.repository.VendorStatusEventRepository;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds a {@link CaseHistory} for each case from every source that exists, best first:
 * <ol>
 *   <li>recorded status and vendor events (precise, complete from the day they were introduced);</li>
 *   <li>timeline audit entries that carry the old and new status (precise, reconstructed);</li>
 *   <li>timestamps stored on the case (processed, completed, IMEKA upload);</li>
 *   <li>dates stored on the case (images received, sent dates): date only.</li>
 * </ol>
 * A weaker source is added only where a stronger one has nothing for the same step, so the same transition is never
 * counted twice and a precise record is never replaced by a vaguer one. Nothing is made up: whatever no source covers
 * stays missing and the calculator reports it as unknown.
 *
 * Internal component without user context; the secured entry points are the dashboard services.
 */
@Component
public class CaseHistoryAssembler {

    private final CaseStatusEventRepository statusEvents;
    private final VendorStatusEventRepository vendorEvents;
    private final AuditEventRepository audit;
    private final Clock clock;

    public CaseHistoryAssembler(
            CaseStatusEventRepository statusEvents,
            VendorStatusEventRepository vendorEvents,
            AuditEventRepository audit,
            Clock clock
    ) {
        this.statusEvents = statusEvents;
        this.vendorEvents = vendorEvents;
        this.audit = audit;
        this.clock = clock;
    }

    public Map<Long, CaseHistory> assemble(Collection<CaseRecordEntity> cases) {
        Map<Long, CaseHistory> result = new HashMap<>();

        if (cases.isEmpty()) {
            return result;
        }

        List<Long> ids = cases.stream().map(CaseRecordEntity::getId).toList();
        Map<Long, List<CaseStatusEventEntity>> recorded = group(statusEvents.findByCaseRecordIdIn(ids), CaseStatusEventEntity::getCaseRecordId);
        Map<Long, List<VendorStatusEventEntity>> recordedVendor = group(vendorEvents.findByCaseRecordIdIn(ids), VendorStatusEventEntity::getCaseRecordId);
        Map<Long, List<AuditEventEntity>> audits = group(audit.findByCaseRecordIdInAndTimelineEventTrue(ids), AuditEventEntity::getCaseRecordId);

        for (CaseRecordEntity c : cases) {
            result.put(c.getId(), build(c,
                    recorded.getOrDefault(c.getId(), List.of()),
                    recordedVendor.getOrDefault(c.getId(), List.of()),
                    audits.getOrDefault(c.getId(), List.of())));
        }

        return result;
    }

    CaseHistory build(
            CaseRecordEntity c,
            List<CaseStatusEventEntity> recorded,
            List<VendorStatusEventEntity> recordedVendor,
            List<AuditEventEntity> audits
    ) {
        ZoneId zone = clock.getZone();
        List<Transition> transitions = new ArrayList<>();

        for (CaseStatusEventEntity e : recorded) {
            transitions.add(new Transition(e.getFromStatus(), e.getToStatus(), e.getOccurredAt(), Provenance.RECORDED));
        }

        // 2. audit trail
        for (AuditEventEntity a : audits) {
            Instant at = a.getCreatedAt() == null ? null : a.getCreatedAt().atZone(zone).toInstant();

            if (at == null) {
                continue;
            }

            if ("PATIENT_CREATED".equals(a.getEventType())) {
                addIfMissing(transitions, new Transition(null, PatientStatus.UPCOMING, at, Provenance.AUDIT_DERIVED), zone);
                continue;
            }

            PatientStatus from = parseStatus(a.getOldValue());
            PatientStatus to = parseStatus(a.getNewValue());

            if (from != null && to != null && from != to) {
                addIfMissing(transitions, new Transition(from, to, at, Provenance.AUDIT_DERIVED), zone);
            }
        }

        // 3. timestamps on the case
        if (c.getProcessedDate() != null) {
            addIfMissing(transitions, new Transition(null, PatientStatus.PROCESSED, instant(c.getProcessedDate(), zone), Provenance.CASE_DATES), zone);
        }

        if (c.getCompletedDate() != null) {
            addIfMissing(transitions, new Transition(null, PatientStatus.COMPLETED, instant(c.getCompletedDate(), zone), Provenance.CASE_DATES), zone);
        }

        // 4. dates only
        if (c.getImagesReceivedDate() != null) {
            addIfMissing(transitions, new Transition(null, PatientStatus.ACQUIRED, startOfDay(c.getImagesReceivedDate(), zone), Provenance.DATE_ONLY), zone);
        }

        transitions.sort(Comparator.comparing(Transition::at));

        boolean beginsAtCreation = transitions.stream().anyMatch(t -> t.from() == null && t.to() == PatientStatus.UPCOMING
                && t.provenance().isPrecise());

        return new CaseHistory(c.getId(), c.getPatientStatus(), transitions, vendorEvents(c, recordedVendor, zone), beginsAtCreation);
    }

    // ------------------------------------------------------------------ vendors

    private List<VendorEvent> vendorEvents(CaseRecordEntity c, List<VendorStatusEventEntity> recorded, ZoneId zone) {
        List<VendorEvent> events = new ArrayList<>();

        for (VendorStatusEventEntity e : recorded) {
            events.add(new VendorEvent(e.getVendor(), e.getFromStatus(), e.getToStatus(), e.getOccurredAt(), Provenance.RECORDED));
        }

        boolean imeka = recorded.stream().anyMatch(e -> e.getVendor() == Vendor.IMEKA);
        boolean duramap = recorded.stream().anyMatch(e -> e.getVendor() == Vendor.DURAMAP);
        boolean neuroreader = recorded.stream().anyMatch(e -> e.getVendor() == Vendor.NEUROREADER);

        if (!imeka) {
            if (c.getImekaSentDate() != null) {
                events.add(new VendorEvent(Vendor.IMEKA, null, ThirdPartyStatus.SENT, startOfDay(c.getImekaSentDate(), zone), Provenance.DATE_ONLY));
            }

            if (c.getImekaUploadedDate() != null) {
                events.add(new VendorEvent(Vendor.IMEKA, null, ThirdPartyStatus.UPLOADED, instant(c.getImekaUploadedDate(), zone), Provenance.CASE_DATES));
            }
        }

        if (!duramap && c.getDuramapSentDate() != null) {
            events.add(new VendorEvent(Vendor.DURAMAP, null, ThirdPartyStatus.SENT, startOfDay(c.getDuramapSentDate(), zone), Provenance.DATE_ONLY));
        }

        if (!neuroreader && c.getNeuroreaderSentDate() != null) {
            events.add(new VendorEvent(Vendor.NEUROREADER, null, ThirdPartyStatus.SENT, startOfDay(c.getNeuroreaderSentDate(), zone), Provenance.DATE_ONLY));
        }

        return events;
    }

    // ------------------------------------------------------------------ helpers

    /** Adds a weaker transition only when no stronger one already describes the same step (same status, within a day). */
    private static void addIfMissing(List<Transition> existing, Transition candidate, ZoneId zone) {
        for (Transition t : existing) {
            if (t.to() != candidate.to()) {
                continue;
            }

            boolean sameStep = candidate.provenance() == Provenance.DATE_ONLY
                    ? t.at().atZone(zone).toLocalDate().equals(candidate.at().atZone(zone).toLocalDate())
                    : Duration.between(t.at(), candidate.at()).abs().compareTo(Duration.ofDays(1)) <= 0;

            if (sameStep) {
                return;
            }
        }

        existing.add(candidate);
    }

    private static PatientStatus parseStatus(String value) {
        if (value == null) {
            return null;
        }

        try {
            return PatientStatus.valueOf(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static Instant instant(LocalDateTime time, ZoneId zone) {
        return time.atZone(zone).toInstant();
    }

    private static Instant startOfDay(LocalDate date, ZoneId zone) {
        return date.atStartOfDay(zone).toInstant();
    }

    private static <T> Map<Long, List<T>> group(List<T> items, java.util.function.Function<T, Long> key) {
        Map<Long, List<T>> map = new HashMap<>();

        for (T item : items) {
            map.computeIfAbsent(key.apply(item), k -> new ArrayList<>()).add(item);
        }

        return map;
    }
}
