package com.bms.processing.service;

import jakarta.annotation.PreDestroy;
import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.PDVInputStream;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.TransferCapability;
import org.dcm4che3.net.service.BasicCEchoSCP;
import org.dcm4che3.net.service.BasicCStoreSCP;
import org.dcm4che3.net.service.DicomServiceException;
import org.dcm4che3.net.service.DicomServiceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * In-process C-STORE receiver used while retrieving reports from the archive (C-MOVE destination).
 *
 * The listener stays up between retrievals on purpose: stopping it caused "port already in use" failures on
 * the next retrieval. Because it stays up, it must not trust whoever connects: it only accepts objects that a
 * retrieval has announced (see {@link IncomingDicomStore}), optionally only from configured calling AE titles
 * ({@code prism.dicom.listener.accepted-calling-aets}), and should additionally be firewalled to the archive.
 */
@Service
public class DicomStoreScpService {

    private static final Logger log = LoggerFactory.getLogger(DicomStoreScpService.class);

    private final String[] acceptedCallingAets;
    private final long maxObjectBytes;

    private volatile boolean running = false;
    private volatile int listeningPort = -1;
    private volatile String listeningAeTitle;
    private volatile IncomingDicomStore incoming;

    private Device device;
    private ExecutorService executorService;
    private ScheduledExecutorService scheduledExecutorService;

    public DicomStoreScpService(
            @Value("${prism.dicom.listener.accepted-calling-aets:}") String acceptedCallingAets,
            @Value("${prism.dicom.listener.max-object-mb:100}") long maxObjectMb
    ) {
        this.acceptedCallingAets = Arrays.stream(acceptedCallingAets.split(","))
                .map(String::trim)
                .filter(value -> !value.isEmpty())
                .toArray(String[]::new);
        this.maxObjectBytes = Math.max(1, maxObjectMb) * 1024L * 1024L;
    }

    public synchronized boolean startListener(String aeTitle, int port, String storagePath) {
        // already listening: a second start would fail with "port already in use" - updated 6162026
        if (running) {
            return true;
        }

        try {
            Path incomingDir = Path.of(storagePath, "incoming-dicom");
            Files.createDirectories(incomingDir);

            incoming = new IncomingDicomStore(incomingDir, maxObjectBytes);

            device = new Device("prism-dashboard-store-scp");
            ApplicationEntity applicationEntity = new ApplicationEntity(aeTitle);

            DicomServiceRegistry serviceRegistry = new DicomServiceRegistry();
            serviceRegistry.addDicomService(new BasicCEchoSCP());
            serviceRegistry.addDicomService(createStoreScp());
            applicationEntity.setDimseRQHandler(serviceRegistry);

            if (acceptedCallingAets.length > 0) {
                applicationEntity.setAcceptedCallingAETitles(acceptedCallingAets);
            }

            Connection connection = new Connection();
            connection.setPort(port);
            DicomTimeouts.apply(connection);

            executorService = Executors.newCachedThreadPool();
            scheduledExecutorService = Executors.newSingleThreadScheduledExecutor();

            device.setExecutor(executorService);
            device.setScheduledExecutor(scheduledExecutorService);

            device.addConnection(connection);
            device.addApplicationEntity(applicationEntity);
            applicationEntity.addConnection(connection);

            applicationEntity.addTransferCapability(
                    new TransferCapability(
                            null,
                            UID.Verification,
                            TransferCapability.Role.SCP,
                            UID.ImplicitVRLittleEndian
                    )
            );

            // transfer capabilities for the dashboard, so that it can talk to archives - updated 6182026
            applicationEntity.addTransferCapability(
                    new TransferCapability(
                            null,
                            UID.EncapsulatedPDFStorage,
                            TransferCapability.Role.SCP,
                            UID.ImplicitVRLittleEndian,
                            UID.ExplicitVRLittleEndian,
                            UID.ExplicitVRBigEndian
                    )
            );

            // opens the listener port so the archive can send the requested report back - 6152026
            device.bindConnections();

            running = true;
            listeningPort = port;
            listeningAeTitle = aeTitle;

            log.info("DICOM store listener started on port {} (AE {})", port, aeTitle);

            return true;

        } catch (Exception ex) {
            log.error("DICOM store listener could not start: {}", ex.getClass().getSimpleName());

            shutdownResources();

            return false;
        }
    }

    private BasicCStoreSCP createStoreScp() {
        return new BasicCStoreSCP("*") {

            @Override
            protected void store(
                    Association association,
                    org.dcm4che3.net.pdu.PresentationContext pc,
                    Attributes request,
                    PDVInputStream data,
                    Attributes response
            ) throws IOException {
                IncomingDicomStore store = incoming;

                if (store == null) {
                    throw new DicomServiceException(Status.ProcessingFailure, "Receiver is not ready.");
                }

                try {
                    store.store(request.getString(Tag.AffectedSOPInstanceUID), data);

                } catch (IncomingDicomStore.RejectedObjectException ex) {
                    // Unsolicited, malformed or oversized: refuse, and never log what the sender claimed.
                    log.warn("Rejected incoming DICOM object: {}", ex.getMessage());
                    throw new DicomServiceException(Status.ProcessingFailure, ex.getMessage());
                }

                response.setInt(Tag.Status, org.dcm4che3.data.VR.US, Status.Success);
            }
        };
    }

    /** Announces that the archive is about to send this object; unannounced objects are refused. */
    public void expect(String sopInstanceUid) {
        requireReady().expect(sopInstanceUid);
    }

    /** Waits for an announced object. Empty if it did not arrive in time. */
    public Optional<Path> awaitReceived(String sopInstanceUid, long timeoutMillis) {
        try {
            return requireReady().await(sopInstanceUid, timeoutMillis, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        }
    }

    public void release(String sopInstanceUid, boolean deleteReceivedFile) {
        IncomingDicomStore store = incoming;

        if (store != null) {
            store.release(sopInstanceUid, deleteReceivedFile);
        }
    }

    public boolean isRunning() {
        return running;
    }

    public int getListeningPort() {
        return listeningPort;
    }

    public String getListeningAeTitle() {
        return listeningAeTitle;
    }

    @PreDestroy
    public synchronized void stop() {
        shutdownResources();
    }

    private IncomingDicomStore requireReady() {
        IncomingDicomStore store = incoming;

        if (!running || store == null) {
            throw new IllegalStateException("The DICOM listener is not running.");
        }

        return store;
    }

    private void shutdownResources() {
        running = false;
        listeningPort = -1;
        listeningAeTitle = null;

        if (device != null) {
            try {
                device.unbindConnections();
            } catch (RuntimeException ignored) {
                // best effort during shutdown
            }
        }

        if (executorService != null) {
            executorService.shutdownNow();
        }

        if (scheduledExecutorService != null) {
            scheduledExecutorService.shutdownNow();
        }

        device = null;
        executorService = null;
        scheduledExecutorService = null;
    }
}
