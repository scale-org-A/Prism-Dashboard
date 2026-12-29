package com.bms.processing.service.queue;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.DiscoveredStudyEntity;
import com.bms.processing.model.PatientStatus;
import com.bms.processing.service.CaseRecordService;
import com.bms.processing.service.discovery.IncomingStudyService;
import com.bms.processing.service.discovery.IncomingStudyService.Filter;
import com.bms.processing.service.discovery.IncomingStudyService.Queue;
import com.bms.processing.service.queue.QueueModel.Severity;
import com.bms.processing.service.queue.QueueModel.Snapshot;
import com.bms.processing.service.queue.QueueModel.Target;
import com.bms.processing.support.MutableClock;
import com.bms.processing.support.SyntheticData;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The two cards the overview gained: studies dated today, and cases in processing. */
class OverviewQueueProvidersTest {

    private static CaseRecordEntity caseIn(String suffix, PatientStatus status) {
        CaseRecordEntity c = SyntheticData.adultCase(suffix);
        c.setPatientStatus(status);

        return c;
    }

    // ------------------------------------------------------------ today's studies

    @Test
    void todaysStudiesAreAskedForByTheClocksDateAndOnlyOpenOnes() {
        IncomingStudyService studies = mock(IncomingStudyService.class);
        when(studies.find(org.mockito.ArgumentMatchers.any())).thenReturn(List.of());
        MutableClock clock = new MutableClock(Instant.parse("2026-10-01T23:30:00Z"));

        new QueueProviders.TodaysStudies(studies, clock).snapshot();

        ArgumentCaptor<Filter> filter = ArgumentCaptor.forClass(Filter.class);
        verify(studies).find(filter.capture());
        assertEquals(Queue.OPEN, filter.getValue().queue());
        assertEquals(LocalDate.of(2026, 10, 1), filter.getValue().from());
        assertEquals(LocalDate.of(2026, 10, 1), filter.getValue().to());
    }

    @Test
    void theTodayCardIsInformationNotAnAlarmAndLinksToTheQueue() {
        IncomingStudyService studies = mock(IncomingStudyService.class);
        DiscoveredStudyEntity s = new DiscoveredStudyEntity();
        s.setPatientName("TESTPATIENT^SYNTHETIC");
        s.setModalities("MR");
        when(studies.find(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(s, s, s));

        Snapshot snapshot = new QueueProviders.TodaysStudies(studies, new MutableClock(Instant.parse("2026-10-01T12:00:00Z"))).snapshot();

        assertEquals("incoming-today", snapshot.key());
        assertEquals(3, snapshot.count());
        assertEquals(Severity.NORMAL, snapshot.severity(), "arriving studies are the normal course of work");
        assertEquals("/upcoming", snapshot.route());
        assertEquals("TESTPATIENT, SYNTHETIC", snapshot.rows().get(0).label());
        assertEquals("MR", snapshot.rows().get(0).detail());
        assertEquals(Target.STUDY, snapshot.rows().get(0).target());
    }

    @Test
    void aStudyThatReportedNoModalityOrNameStillShowsAsARow() {
        IncomingStudyService studies = mock(IncomingStudyService.class);
        when(studies.find(org.mockito.ArgumentMatchers.any())).thenReturn(List.of(new DiscoveredStudyEntity()));

        Snapshot snapshot = new QueueProviders.TodaysStudies(studies, new MutableClock(Instant.parse("2026-10-01T12:00:00Z"))).snapshot();

        assertEquals("(no name)", snapshot.rows().get(0).label());
        assertEquals("modality not reported", snapshot.rows().get(0).detail());
    }

    // ------------------------------------------------------------ active processing

    @Test
    void casesAreInProcessingWhenAcquiredOrWithAVendorAndNeverWhenPendingDeletion() {
        CaseRecordService cases = mock(CaseRecordService.class);
        CaseRecordEntity pending = caseIn("PD", PatientStatus.PROCESSING);
        pending.setDeletionStatus(CaseRecordEntity.DELETION_PENDING);
        when(cases.findAll()).thenReturn(List.of(
                caseIn("A", PatientStatus.ACQUIRED), caseIn("B", PatientStatus.PROCESSING),
                caseIn("C", PatientStatus.PROCESSED), caseIn("D", PatientStatus.UPCOMING), caseIn("E", PatientStatus.COMPLETED),
                caseIn("F", PatientStatus.ON_HOLD), pending));

        Snapshot snapshot = new QueueProviders.ActiveProcessing(cases).snapshot();

        assertEquals("active-processing", snapshot.key());
        assertEquals(2, snapshot.count());
        assertEquals(Severity.NORMAL, snapshot.severity());
        assertEquals("/processing", snapshot.route());
        assertTrue(snapshot.rows().stream().allMatch(r -> r.target() == Target.CASE));
    }

    @Test
    void theRowsAreASampleButTheCountIsTheWholeQueue() {
        CaseRecordService cases = mock(CaseRecordService.class);
        List<CaseRecordEntity> many = new ArrayList<>();

        for (int i = 0; i < QueueProviders.SAMPLE + 4; i++) {
            many.add(caseIn("M" + i, PatientStatus.PROCESSING));
        }

        when(cases.findAll()).thenReturn(many);

        Snapshot snapshot = new QueueProviders.ActiveProcessing(cases).snapshot();

        assertEquals(QueueProviders.SAMPLE + 4, snapshot.count());
        assertEquals(QueueProviders.SAMPLE, snapshot.rows().size());
    }

    @Test
    void anEmptyProcessingQueueHasNoRowsAndNothingToAlarmAbout() {
        CaseRecordService cases = mock(CaseRecordService.class);
        when(cases.findAll()).thenReturn(List.of());

        Snapshot snapshot = new QueueProviders.ActiveProcessing(cases).snapshot();

        assertEquals(0, snapshot.count());
        assertTrue(snapshot.rows().isEmpty());
    }
}
