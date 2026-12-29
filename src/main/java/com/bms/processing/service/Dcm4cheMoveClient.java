package com.bms.processing.service;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.model.DicomReportResult;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.DimseRSP;
import org.dcm4che3.net.Priority;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.pdu.AAssociateRQ;
import org.dcm4che3.net.pdu.PresentationContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/** C-MOVE for a single report object, with bounded timeouts and an explanation for every failure status. */
@Component
public class Dcm4cheMoveClient implements DicomMoveClient {

    private static final Logger log = LoggerFactory.getLogger(Dcm4cheMoveClient.class);

    @Override
    public MoveOutcome moveReport(DicomConfigEntity config, DicomReportResult report) {
        Association association = null;
        ExecutorService executorService = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduledExecutorService = Executors.newSingleThreadScheduledExecutor();

        try {
            Device device = new Device("prism-dashboard-move-scu");
            device.setExecutor(executorService);
            device.setScheduledExecutor(scheduledExecutorService);

            ApplicationEntity localAe = new ApplicationEntity(config.getLocalAeTitle());

            Connection localConnection = DicomTimeouts.apply(new Connection());
            Connection remoteConnection = new Connection();
            remoteConnection.setHostname(config.getRemoteHost());
            remoteConnection.setPort(config.getRemotePort());

            device.addConnection(localConnection);
            device.addApplicationEntity(localAe);
            localAe.addConnection(localConnection);

            AAssociateRQ request = new AAssociateRQ();
            request.setCallingAET(config.getLocalAeTitle());
            request.setCalledAET(config.getRemoteAeTitle());
            request.addPresentationContext(new PresentationContext(
                    1, UID.StudyRootQueryRetrieveInformationModelMove, UID.ImplicitVRLittleEndian));

            association = localAe.connect(localConnection, remoteConnection, request);

            Attributes keys = new Attributes();
            keys.setString(Tag.QueryRetrieveLevel, VR.CS, "IMAGE");
            keys.setString(Tag.StudyInstanceUID, VR.UI, report.getStudyInstanceUid());
            keys.setString(Tag.SeriesInstanceUID, VR.UI, report.getSeriesInstanceUid());
            keys.setString(Tag.SOPInstanceUID, VR.UI, report.getSopInstanceUid());

            // the archive sends the object to the configured retrieve AE title - updated 6162026
            DimseRSP response = association.cmove(
                    UID.StudyRootQueryRetrieveInformationModelMove,
                    Priority.NORMAL,
                    keys,
                    UID.ImplicitVRLittleEndian,
                    config.getRetrieveAeTitle()
            );

            // Pending responses carry progress; only the final one decides the outcome.
            while (response.next()) {
                Attributes command = response.getCommand();
                int status = command.getInt(Tag.Status, -1);

                if (Status.isPending(status)) {
                    continue;
                }

                int failed = command.getInt(Tag.NumberOfFailedSuboperations, 0);

                return new MoveOutcome(
                        status == Status.Success || status == Status.OneOrMoreFailures,
                        status,
                        failed,
                        describe(status, failed, config.getRetrieveAeTitle())
                );
            }

            return MoveOutcome.failed("The archive closed the connection without a final response.");

        } catch (Exception ex) {
            log.warn("DICOM move failed: {}", ex.getClass().getSimpleName());
            return MoveOutcome.failed("Could not complete the request to the archive ("
                    + ex.getClass().getSimpleName() + "). Check the DICOM configuration and network.");

        } finally {
            if (association != null && association.isReadyForDataTransfer()) {
                try {
                    association.release();
                } catch (Exception ignored) {
                    // the connection is being discarded anyway
                }
            }

            executorService.shutdown();
            scheduledExecutorService.shutdown();
        }
    }

    static String describe(int status, int failedSuboperations, String retrieveAe) {
        if (status == Status.Success) {
            return "The archive completed the transfer.";
        }

        if (status == Status.OneOrMoreFailures) {
            return "The archive finished with warnings (" + failedSuboperations + " failed sub-operation(s)).";
        }

        if (status == Status.MoveDestinationUnknown) {
            return "The archive does not recognise the receiving AE title '" + retrieveAe
                    + "'. It must be registered on the archive.";
        }

        if (status == Status.Cancel) {
            return "The transfer was cancelled.";
        }

        if (status == Status.OutOfResources || status == Status.UnableToCalculateNumberOfMatches
                || status == Status.UnableToPerformSubOperations) {
            return "The archive could not perform the transfer (status 0x"
                    + Integer.toHexString(status).toUpperCase() + "). Try again later.";
        }

        if (status == Status.IdentifierDoesNotMatchSOPClass) {
            return "The archive did not accept the request for this report.";
        }

        if ((status & 0xF000) == 0xC000) {
            return "The archive could not process the request (status 0x"
                    + Integer.toHexString(status).toUpperCase() + ").";
        }

        return "The archive returned an unexpected status (0x" + Integer.toHexString(status).toUpperCase() + ").";
    }
}
