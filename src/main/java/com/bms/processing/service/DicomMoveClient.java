package com.bms.processing.service;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.model.DicomReportResult;

/**
 * Asks the archive to send one object to our receiver (C-MOVE). A seam so the retrieval workflow can be
 * tested without a DICOM network.
 */
public interface DicomMoveClient {

    MoveOutcome moveReport(DicomConfigEntity config, DicomReportResult report);

    /**
     * @param completed          the archive reported that the move finished (success, or finished with warnings)
     * @param status             final DICOM status, or -1 if no final status was received
     * @param failedSuboperations number of sub-operations the archive reported as failed
     * @param message            administrator-readable explanation, never containing patient data
     */
    record MoveOutcome(boolean completed, int status, int failedSuboperations, String message) {

        public static MoveOutcome failed(String message) {
            return new MoveOutcome(false, -1, 0, message);
        }
    }
}
