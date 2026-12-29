package com.bms.processing.service.sla;

import com.bms.processing.entity.AuditEventEntity;
import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;
import com.bms.processing.repository.AuditEventRepository;
import com.bms.processing.repository.CaseStatusEventRepository;
import com.bms.processing.repository.VendorStatusEventRepository;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/** History is merged from every source, best first, and weaker sources never duplicate or override stronger ones. */
class CaseHistoryAssemblerTest {

    private static final ZoneId ZONE = ZoneId.of("America/Chicago");
    private final CaseHistoryAssembler assembler = new CaseHistoryAssembler(
            mock(CaseStatusEventRepository.class), mock(VendorStatusEventRepository.class), mock(AuditEventRepository.class),
            Clock.system(ZONE));

    private static AuditEventEntity audit(String type, String from, String to, LocalDateTime at) {
        AuditEventEntity e = new AuditEventEntity();
        e.setEventType(type);
        e.setOldValue(from);
        e.setNewValue(to);
        e.setCreatedAt(at);
        e.setTimelineEvent(true);
        return e;
    }

    private static Instant at(LocalDateTime t) {
        return t.atZone(ZONE).toInstant();
    }

    @Test
    void auditEntriesWithOldAndNewStatusBecomeDerivedTransitionsAndCreationStartsTheHistory() {
        CaseRecordEntity c = SyntheticData.adultCase("1");
        c.setPatientStatus(PatientStatus.PROCESSING);

        CaseHistory h = assembler.build(c, List.of(), List.of(), List.of(
                audit("PATIENT_CREATED", null, "Last, First", LocalDateTime.of(2026, 10, 5, 9, 0)),
                audit("IMAGES_RECEIVED", "UPCOMING", "ACQUIRED", LocalDateTime.of(2026, 10, 6, 10, 0)),
                audit("PROCESSING_STARTED", "ACQUIRED", "PROCESSING", LocalDateTime.of(2026, 10, 6, 14, 0)),
                audit("CASE_ISSUE_CREATED", "x", "y", LocalDateTime.of(2026, 10, 6, 15, 0))));

        assertEquals(List.of(PatientStatus.UPCOMING, PatientStatus.ACQUIRED, PatientStatus.PROCESSING),
                h.transitions().stream().map(Transition::to).toList(), "an event whose values are not statuses is ignored");
        assertTrue(h.transitions().stream().allMatch(t -> t.provenance() == Provenance.AUDIT_DERIVED));
        assertTrue(h.beginsAtCreation());
    }

    @Test
    void aDateOnlyMilestoneIsSkippedWhenAnAuditEntryAlreadyDescribesThatStep() {
        CaseRecordEntity c = SyntheticData.adultCase("1");
        c.setPatientStatus(PatientStatus.COMPLETED);
        c.setImagesReceivedDate(LocalDate.of(2026, 10, 6));
        c.setProcessedDate(LocalDateTime.of(2026, 10, 8, 9, 0));
        c.setCompletedDate(LocalDateTime.of(2026, 10, 9, 11, 0));

        CaseHistory h = assembler.build(c, List.of(), List.of(), List.of(
                audit("IMAGES_RECEIVED", "UPCOMING", "ACQUIRED", LocalDateTime.of(2026, 10, 6, 10, 0)),
                audit("CASE_COMPLETED", "PROCESSED", "COMPLETED", LocalDateTime.of(2026, 10, 9, 11, 0))));

        long acquired = h.transitions().stream().filter(t -> t.to() == PatientStatus.ACQUIRED).count();
        long completed = h.transitions().stream().filter(t -> t.to() == PatientStatus.COMPLETED).count();

        assertEquals(1, acquired, "the same step is not counted twice");
        assertEquals(1, completed);
        assertEquals(Provenance.AUDIT_DERIVED, h.transitions().stream().filter(t -> t.to() == PatientStatus.ACQUIRED).findFirst().orElseThrow().provenance(),
                "the more precise source wins");
        assertEquals(Provenance.CASE_DATES, h.transitions().stream().filter(t -> t.to() == PatientStatus.PROCESSED).findFirst().orElseThrow().provenance());
        assertFalse(h.beginsAtCreation(), "no creation was recorded");
    }

    @Test
    void aCaseWithOnlyStoredDatesGetsDateOnlyAndCaseDateTransitionsAndNothingElse() {
        CaseRecordEntity c = SyntheticData.adultCase("1");
        c.setPatientStatus(PatientStatus.COMPLETED);
        c.setImagesReceivedDate(LocalDate.of(2026, 10, 6));
        c.setCompletedDate(LocalDateTime.of(2026, 10, 9, 11, 0));

        CaseHistory h = assembler.build(c, List.of(), List.of(), List.of());

        assertEquals(List.of(PatientStatus.ACQUIRED, PatientStatus.COMPLETED), h.transitions().stream().map(Transition::to).toList());
        assertEquals(Provenance.DATE_ONLY, h.transitions().get(0).provenance());
        assertEquals(Provenance.CASE_DATES, h.transitions().get(1).provenance());
        assertEquals(at(LocalDateTime.of(2026, 10, 9, 11, 0)), h.transitions().get(1).at());
    }

    @Test
    void imekaDatesBecomeVendorEventsOfTheRightPrecisionAndOtherVendorsHaveOnlyASentDate() {
        CaseRecordEntity c = SyntheticData.adultCase("1");
        c.setPatientStatus(PatientStatus.PROCESSED);
        c.setImekaSentDate(LocalDate.of(2026, 10, 6));
        c.setImekaUploadedDate(LocalDateTime.of(2026, 10, 6, 15, 0));
        c.setDuramapSentDate(LocalDate.of(2026, 10, 6));

        CaseHistory h = assembler.build(c, List.of(), List.of(), List.of());

        var imeka = h.vendorEvents().stream().filter(e -> e.vendor() == Vendor.IMEKA).toList();
        assertEquals(List.of(ThirdPartyStatus.SENT, ThirdPartyStatus.UPLOADED), imeka.stream().map(VendorEvent::to).toList());
        assertEquals(Provenance.DATE_ONLY, imeka.get(0).provenance());
        assertEquals(Provenance.CASE_DATES, imeka.get(1).provenance());

        var duramap = h.vendorEvents().stream().filter(e -> e.vendor() == Vendor.DURAMAP).toList();
        assertEquals(1, duramap.size(), "no result time exists for DuraMap, so none is invented");
    }
}
