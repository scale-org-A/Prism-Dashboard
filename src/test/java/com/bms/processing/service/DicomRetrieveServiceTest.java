package com.bms.processing.service;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.model.DicomReportResult;
import com.bms.processing.model.DicomRetrieveResult;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.io.DicomOutputStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The retrieval workflow with the network (archive and receiver) replaced by test doubles. */
class DicomRetrieveServiceTest {

    private static final String STUDY = "1.2.3";
    private static final String SERIES = "1.2.3.4";
    private static final String SOP = "1.2.3.4.5";
    private static final Long CASE_ID = 42L;

    @TempDir
    Path storage;

    private DicomStoreScpService receiver;
    private DicomConfigService configService;
    private PatientFileService patientFiles;
    private CaseRecordService cases;
    private AuditEventService audit;
    private DicomMoveClient move;
    private DicomRetrieveService service;

    @BeforeEach
    void setUp() {
        receiver = mock(DicomStoreScpService.class);
        configService = mock(DicomConfigService.class);
        patientFiles = mock(PatientFileService.class);
        cases = mock(CaseRecordService.class);
        audit = mock(AuditEventService.class);
        move = mock(DicomMoveClient.class);

        DicomConfigEntity config = new DicomConfigEntity();
        config.setRetrieveAeTitle("PRISMRX");
        config.setRetrievePort(11113);
        when(configService.getActiveConfiguration()).thenReturn(config);
        when(receiver.startListener(anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString())).thenReturn(true);

        service = new DicomRetrieveService(
                receiver, configService, new DicomPdfExtractorService(), patientFiles, cases, audit,
                move, storage.toString(), 1);
    }

    private DicomReportResult report() {
        DicomReportResult report = new DicomReportResult();
        report.setStudyInstanceUid(STUDY);
        report.setSeriesInstanceUid(SERIES);
        report.setSopInstanceUid(SOP);
        return report;
    }

    private Path dicomWithDocument(String content) throws Exception {
        Attributes attributes = new Attributes();
        attributes.setString(Tag.SOPClassUID, VR.UI, UID.EncapsulatedPDFStorage);
        attributes.setString(Tag.SOPInstanceUID, VR.UI, SOP);
        attributes.setBytes(Tag.EncapsulatedDocument, VR.OB, content.getBytes(StandardCharsets.ISO_8859_1));

        Path file = storage.resolve("received-" + System.nanoTime() + ".dcm");

        try (DicomOutputStream out = new DicomOutputStream(file.toFile())) {
            out.writeDataset(attributes.createFileMetaInformation(UID.ExplicitVRLittleEndian), attributes);
        }

        return file;
    }

    private void archiveAnswers(boolean completed, String message) {
        when(move.moveReport(any(), any())).thenReturn(
                new DicomMoveClient.MoveOutcome(completed, completed ? 0 : 0xA801, 0, message));
    }

    @Test
    void successfulRetrievalStoresTheReportMarksImekaAndCleansUpTheDicomObject() throws Exception {
        archiveAnswers(true, "ok");
        when(receiver.awaitReceived(eq(SOP), anyLong())).thenReturn(Optional.of(dicomWithDocument("%PDF-1.4 synthetic report")));

        DicomRetrieveResult result = service.retrieveReport(CASE_ID, report(), "ignored");

        assertTrue(result.isSuccess(), result.getMessage());
        assertTrue(Files.readString(Path.of(result.getFilePath()), StandardCharsets.ISO_8859_1).startsWith("%PDF"));
        assertEquals(storage.resolve("patient-files").resolve("42").resolve("imeka-report-" + SOP + ".pdf"),
                Path.of(result.getFilePath()));

        var order = inOrder(receiver, patientFiles, cases, audit);
        order.verify(receiver).expect(SOP);
        order.verify(patientFiles).registerRetrievedReport(eq(CASE_ID), any(), eq("IMEKA Report.pdf"), eq("IMEKA"));
        order.verify(cases).markImekaUploadedFromReport(CASE_ID);
        order.verify(audit).logEvent(eq(CASE_ID), eq("REPORT_RETRIEVED"), anyString(), any(), any(), any(), eq(true));

        verify(receiver).release(SOP, true);
    }

    @Test
    void invalidIdentifiersAreRejectedBeforeAnyNetworkActivity() {
        DicomReportResult bad = report();
        bad.setSopInstanceUid("../../etc/passwd");

        DicomRetrieveResult result = service.retrieveReport(CASE_ID, bad, "x");

        assertFalse(result.isSuccess());
        verify(receiver, never()).startListener(any(), org.mockito.ArgumentMatchers.anyInt(), any());
        verify(move, never()).moveReport(any(), any());
        assertFalse(service.retrieveReport(null, report(), "x").isSuccess());
        assertFalse(service.retrieveReport(CASE_ID, null, "x").isSuccess());
    }

    @Test
    void patientsPendingDeletionOrAlreadyHavingTheReportAreRefused() {
        doThrow(new InvalidWorkflowTransitionException("This patient is pending deletion and cannot be modified. Restore the patient first."))
                .when(cases).requireActiveCase(CASE_ID);

        DicomRetrieveResult pending = service.retrieveReport(CASE_ID, report(), "x");
        assertFalse(pending.isSuccess());
        assertTrue(pending.getMessage().contains("pending deletion"));

        org.mockito.Mockito.reset(cases);
        when(patientFiles.hasStoredFile(CASE_ID, "imeka-report-" + SOP + ".pdf")).thenReturn(true);

        DicomRetrieveResult duplicate = service.retrieveReport(CASE_ID, report(), "x");
        assertFalse(duplicate.isSuccess());
        assertTrue(duplicate.getMessage().contains("already been retrieved"));

        verify(move, never()).moveReport(any(), any());
    }

    @Test
    void archiveFailureIsExplainedAndNothingIsStored() throws Exception {
        archiveAnswers(false, "The archive does not recognise the receiving AE title 'PRISMRX'.");

        DicomRetrieveResult result = service.retrieveReport(CASE_ID, report(), "x");

        assertFalse(result.isSuccess());
        assertTrue(result.getMessage().contains("does not recognise the receiving AE title"), result.getMessage());
        verify(patientFiles, never()).registerRetrievedReport(any(), any(), any(), any());
        verify(receiver).release(SOP, true);
    }

    @Test
    void anArchiveSuccessWithoutTheObjectArrivingIsAFailureNotASuccess() throws Exception {
        archiveAnswers(true, "ok");
        when(receiver.awaitReceived(eq(SOP), anyLong())).thenReturn(Optional.empty());

        DicomRetrieveResult result = service.retrieveReport(CASE_ID, report(), "x");

        assertFalse(result.isSuccess());
        assertTrue(result.getMessage().contains("did not arrive"), result.getMessage());
        verify(patientFiles, never()).registerRetrievedReport(any(), any(), any(), any());
        verify(cases, never()).markImekaUploadedFromReport(any());
    }

    @Test
    void aDocumentThatIsNotAPdfIsNeverStored() throws Exception {
        archiveAnswers(true, "ok");
        when(receiver.awaitReceived(eq(SOP), anyLong())).thenReturn(Optional.of(dicomWithDocument("<html>not a pdf</html>")));

        DicomRetrieveResult result = service.retrieveReport(CASE_ID, report(), "x");

        assertFalse(result.isSuccess());
        verify(patientFiles, never()).registerRetrievedReport(any(), any(), any(), any());
        assertFalse(Files.exists(storage.resolve("patient-files").resolve("42").resolve("imeka-report-" + SOP + ".pdf")));
    }

    @Test
    void anImportFailureAfterTransferRemovesTheUnregisteredPdf() throws Exception {
        archiveAnswers(true, "ok");
        when(receiver.awaitReceived(eq(SOP), anyLong())).thenReturn(Optional.of(dicomWithDocument("%PDF-1.4 ok")));
        doThrow(new IllegalStateException("database down"))
                .when(patientFiles).registerRetrievedReport(any(), any(), any(), any());

        DicomRetrieveResult result = service.retrieveReport(CASE_ID, report(), "x");

        assertFalse(result.isSuccess());
        assertFalse(result.getMessage().contains("database down"), "internal messages are not shown to users");
        assertFalse(Files.exists(storage.resolve("patient-files").resolve("42").resolve("imeka-report-" + SOP + ".pdf")),
                "no orphan PDF may be left in the case folder");
        verify(receiver).release(SOP, true);
    }

    @Test
    void listenerStartFailureAndMissingConfigurationAreReported() {
        when(receiver.startListener(anyString(), org.mockito.ArgumentMatchers.anyInt(), anyString())).thenReturn(false);
        assertTrue(service.retrieveReport(CASE_ID, report(), "x").getMessage().contains("listener"));
        verify(move, never()).moveReport(any(), any());

        when(configService.getActiveConfiguration()).thenReturn(null);
        assertTrue(service.retrieveReport(CASE_ID, report(), "x").getMessage().contains("No active DICOM configuration"));
    }
}
