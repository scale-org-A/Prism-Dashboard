package com.bms.processing.service;

import org.springframework.security.access.prepost.PreAuthorize;
import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.model.DicomReportResult;
import com.bms.processing.model.DicomRetrieveResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;

/**
 * Retrieves one report from the archive into a patient's files.
 *
 * Sequence: validate -> take the retrieval lock -> start the receiver -> announce the expected object ->
 * C-MOVE -> wait for exactly that object -> extract and verify the PDF -> register it -> clean up.
 *
 * Why it is shaped this way:
 * <ul>
 *   <li>Retrievals are serialized and each waits for its own SOP Instance UID, so one user can never be
 *       handed another patient's report, and a stale file from an earlier retrieval is never reused.</li>
 *   <li>The archive saying "done" is not trusted on its own: success means the object arrived and is a PDF.</li>
 *   <li>The received DICOM file (which carries demographics) is deleted once the PDF is extracted.</li>
 *   <li>Failures return an explanation for the user; logs carry no patient data.</li>
 * </ul>
 */
@Service
public class DicomRetrieveService {

        private static final Logger log = LoggerFactory.getLogger(DicomRetrieveService.class);

        private final DicomStoreScpService dicomStoreScpService;
        private final DicomConfigService dicomConfigService;
        private final DicomPdfExtractorService dicomPdfExtractorService;
        private final PatientFileService patientFileService;
        private final String baseStoragePath;
        private final CaseRecordService caseRecordService;
        private final AuditEventService auditEventService;
        private final DicomMoveClient moveClient;
        private final long receiveTimeoutMillis;
        private final ReentrantLock retrievalLock = new ReentrantLock();

        public DicomRetrieveService(
                DicomStoreScpService dicomStoreScpService,
                DicomConfigService dicomConfigService,
                DicomPdfExtractorService dicomPdfExtractorService,
                PatientFileService patientFileService,
                CaseRecordService caseRecordService,
                AuditEventService auditEventService,
                DicomMoveClient moveClient,
                @Value("${prism.files.storage-path}") String baseStoragePath,
                @Value("${prism.dicom.retrieve.receive-timeout-seconds:30}") long receiveTimeoutSeconds
        ) {
                this.dicomStoreScpService = dicomStoreScpService;
                this.dicomConfigService = dicomConfigService;
                this.dicomPdfExtractorService = dicomPdfExtractorService;
                this.patientFileService = patientFileService;
                this.caseRecordService = caseRecordService;
                this.baseStoragePath = baseStoragePath;
                this.auditEventService = auditEventService;
                this.moveClient = moveClient;
                this.receiveTimeoutMillis = TimeUnit.SECONDS.toMillis(Math.max(1, receiveTimeoutSeconds));
        }

        // retrieve flow starts here, storescp gets started before the archive is asked to send anything - updated 6152026
        @PreAuthorize("@access.canEditOrBms(authentication)")
        public DicomRetrieveResult retrieveReport(
                Long caseRecordId,
                DicomReportResult report,
                String storagePath
        ) {
                DicomRetrieveResult result = new DicomRetrieveResult();

                String sopInstanceUid = report == null ? null : report.getSopInstanceUid();

                if (caseRecordId == null || !IncomingDicomStore.isValidUid(sopInstanceUid)
                        || !IncomingDicomStore.isValidUid(report.getStudyInstanceUid())
                        || !IncomingDicomStore.isValidUid(report.getSeriesInstanceUid())) {
                        return fail(result, "The selected report is not valid.");
                }

                result.setSopInstanceUid(sopInstanceUid);

                try {
                        caseRecordService.requireActiveCase(caseRecordId);
                } catch (InvalidWorkflowTransitionException ex) {
                        return fail(result, ex.getMessage());
                }

                String storedName = "imeka-report-" + sopInstanceUid + ".pdf";

                if (patientFileService.hasStoredFile(caseRecordId, storedName)) {
                        return fail(result, "This report has already been retrieved for this patient.");
                }

                DicomConfigEntity config = dicomConfigService.getActiveConfiguration();

                if (config == null) {
                        return fail(result, "No active DICOM configuration found.");
                }

                boolean locked;

                try {
                        locked = retrievalLock.tryLock(30, TimeUnit.SECONDS);
                } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                        return fail(result, "The retrieval was interrupted.");
                }

                if (!locked) {
                        return fail(result, "Another report is being retrieved. Please try again in a moment.");
                }

                try {
                        return retrieveLocked(caseRecordId, report, sopInstanceUid, storedName, config, result);
                } finally {
                        dicomStoreScpService.release(sopInstanceUid, true);
                        retrievalLock.unlock();
                }
        }

        private DicomRetrieveResult retrieveLocked(
                Long caseRecordId,
                DicomReportResult report,
                String sopInstanceUid,
                String storedName,
                DicomConfigEntity config,
                DicomRetrieveResult result
        ) {
                // reworked to use a configured port rather than have it hard coded - updated 6152026
                // baseStoragePath is injected by spring, the caller's storagePath argument is not used - updated 6242026
                if (!dicomStoreScpService.startListener(
                        config.getRetrieveAeTitle(),
                        config.getRetrievePort(),
                        baseStoragePath
                )) {
                        return fail(result, "Failed to start DICOM listener. Is port "
                                + config.getRetrievePort() + " in use?");
                }

                // only the announced object will be accepted by the receiver
                dicomStoreScpService.expect(sopInstanceUid);

                // once listener is up it now tells archive to send the pdf - 6162026
                DicomMoveClient.MoveOutcome outcome = moveClient.moveReport(config, report);

                if (!outcome.completed()) {
                        return fail(result, "Retrieve request failed: " + outcome.message());
                }

                Optional<Path> received = dicomStoreScpService.awaitReceived(sopInstanceUid, receiveTimeoutMillis);

                if (received.isEmpty()) {
                        return fail(result, "The archive reported the transfer finished, but the report did not arrive within "
                                + (receiveTimeoutMillis / 1000) + " seconds. Check that the retrieve AE title and port "
                                + "are reachable from the archive, then try again.");
                }

                Path extractedPdf = null;

                try {
                        Path targetPdf = Path.of(baseStoragePath, "patient-files", caseRecordId.toString(), storedName);

                        extractedPdf = dicomPdfExtractorService.extractPdf(received.get(), targetPdf);

                        patientFileService.registerRetrievedReport(
                                caseRecordId,
                                extractedPdf,
                                "IMEKA Report.pdf",
                                "IMEKA"
                        );

                        // the PDF landing in Patient Files marks IMEKA uploaded - 6252026
                        caseRecordService.markImekaUploadedFromReport(caseRecordId);

                        // audit event here - 6302026
                        auditEventService.logEvent(
                                caseRecordId,
                                "REPORT_RETRIEVED",
                                "DICOM report retrieved and imported into Patient Files.",
                                null,
                                null,
                                "SYSTEM",
                                true
                        );

                        result.setSuccess(true);
                        result.setFilePath(extractedPdf.toString());
                        result.setMessage("Report retrieved and saved to Patient Files.");

                        return result;

                } catch (Exception ex) {
                        log.warn("Report import failed after transfer: {}", ex.getClass().getSimpleName());

                        // do not leave an unregistered PDF behind
                        if (extractedPdf != null && !patientFileService.hasStoredFile(caseRecordId, storedName)) {
                                try {
                                        Files.deleteIfExists(extractedPdf);
                                } catch (Exception ignored) {
                                        // a leftover file in the case folder is removed with the patient
                                }
                        }

                        return fail(result, "The report was received but could not be saved: " + safeMessage(ex));
                }
        }

        private DicomRetrieveResult fail(DicomRetrieveResult result, String message) {
                result.setSuccess(false);
                result.setMessage(message);
                return result;
        }

        /** Exception text shown to users must not echo file paths. */
        private String safeMessage(Exception ex) {
                if (ex instanceof InvalidWorkflowTransitionException || ex instanceof IllegalArgumentException) {
                        return ex.getMessage();
                }

                if (ex instanceof java.io.IOException) {
                        return "the document in the report is not a valid PDF.";
                }

                return "an unexpected error occurred.";
        }
}
