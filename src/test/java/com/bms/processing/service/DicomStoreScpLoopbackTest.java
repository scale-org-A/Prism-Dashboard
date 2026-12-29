package com.bms.processing.service;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.DataWriterAdapter;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.DimseRSPHandler;
import org.dcm4che3.net.Priority;
import org.dcm4che3.net.Status;
import org.dcm4che3.net.pdu.AAssociateRQ;
import org.dcm4che3.net.pdu.PresentationContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Talks to the real receiver over a real localhost DICOM association, exactly as a hostile or confused peer
 * could, and checks what is accepted and what hits the disk.
 */
class DicomStoreScpLoopbackTest {

    private static final String UID_REQUESTED = "1.2.826.0.1.3680043.8.498.77";

    @TempDir
    Path storage;

    private DicomStoreScpService receiver;
    private int port;

    private ExecutorService executor;
    private ScheduledExecutorService scheduler;

    @BeforeEach
    void start() throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        receiver = new DicomStoreScpService("", 1);
        assertTrue(receiver.startListener("PRISMRX", port, storage.toString()), "receiver must start");

        executor = Executors.newCachedThreadPool();
        scheduler = Executors.newSingleThreadScheduledExecutor();
    }

    @AfterEach
    void stop() {
        receiver.stop();
        executor.shutdownNow();
        scheduler.shutdownNow();
    }

    private int send(String sopInstanceUid, byte[] document) throws Exception {
        Device device = new Device("test-scu");
        device.setExecutor(executor);
        device.setScheduledExecutor(scheduler);

        ApplicationEntity ae = new ApplicationEntity("TESTSCU");
        Connection local = new Connection();
        device.addConnection(local);
        device.addApplicationEntity(ae);
        ae.addConnection(local);

        Connection remote = new Connection();
        remote.setHostname("127.0.0.1");
        remote.setPort(port);

        AAssociateRQ rq = new AAssociateRQ();
        rq.setCallingAET("TESTSCU");
        rq.setCalledAET("PRISMRX");
        rq.addPresentationContext(new PresentationContext(1, UID.EncapsulatedPDFStorage, UID.ExplicitVRLittleEndian));

        Association association = ae.connect(local, remote, rq);

        try {
            Attributes dataset = new Attributes();
            dataset.setString(Tag.SOPClassUID, VR.UI, UID.EncapsulatedPDFStorage);
            dataset.setString(Tag.SOPInstanceUID, VR.UI, sopInstanceUid);
            dataset.setBytes(Tag.EncapsulatedDocument, VR.OB, document);

            AtomicInteger status = new AtomicInteger(-1);
            CountDownLatch done = new CountDownLatch(1);

            association.cstore(
                    UID.EncapsulatedPDFStorage,
                    sopInstanceUid,
                    Priority.NORMAL,
                    new DataWriterAdapter(dataset),
                    UID.ExplicitVRLittleEndian,
                    new DimseRSPHandler(association.nextMessageID()) {
                        @Override
                        public void onDimseRSP(Association as, Attributes cmd, Attributes data) {
                            super.onDimseRSP(as, cmd, data);
                            status.set(cmd.getInt(Tag.Status, -1));
                            done.countDown();
                        }
                    }
            );

            assertTrue(done.await(10, TimeUnit.SECONDS), "no response from receiver");
            return status.get();

        } finally {
            if (association.isReadyForDataTransfer()) {
                association.release();
            }
        }
    }

    private long regularFilesUnder(Path root) throws Exception {
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void anAnnouncedObjectIsAcceptedAndAvailableToTheWaitingRetrieval() throws Exception {
        receiver.expect(UID_REQUESTED);

        int status = send(UID_REQUESTED, "%PDF-1.4 synthetic".getBytes());

        assertEquals(Status.Success, status);

        Optional<Path> received = receiver.awaitReceived(UID_REQUESTED, 2000);
        assertTrue(received.isPresent());
        assertTrue(received.get().startsWith(storage.resolve("incoming-dicom").toAbsolutePath().normalize()));
        assertTrue(Files.size(received.get()) > 0);
    }

    @Test
    void anObjectNobodyAskedForIsRefusedAndNeverWrittenToDisk() throws Exception {
        receiver.expect(UID_REQUESTED);

        int status = send("1.2.999.1", "%PDF-1.4 unsolicited".getBytes());

        assertNotEquals(Status.Success, status, "unsolicited objects must get a failure status");
        assertEquals(0, regularFilesUnder(storage), "nothing may be written for refused objects");
    }

    @Test
    void anObjectWithAHostileUidIsRefusedAndNothingIsWrittenAnywhere() throws Exception {
        receiver.expect(UID_REQUESTED);

        Path outside = storage.getParent().resolve("evil-" + System.nanoTime() + ".dcm");

        int status = send("../" + outside.getFileName().toString().replace(".dcm", ""), "%PDF-1.4 evil".getBytes());

        assertNotEquals(Status.Success, status);
        assertFalse(Files.exists(outside), "path traversal must not escape the quarantine directory");
        assertEquals(0, regularFilesUnder(storage));
    }

    @Test
    void anObjectOverTheSizeLimitIsRefused() throws Exception {
        receiver.expect(UID_REQUESTED);

        // receiver was created with a 1 MB limit
        int status = send(UID_REQUESTED, new byte[2 * 1024 * 1024]);

        assertNotEquals(Status.Success, status);
        assertEquals(0, regularFilesUnder(storage), "an oversized object must leave nothing behind");
        assertEquals(Optional.empty(), receiver.awaitReceived(UID_REQUESTED, 100));
    }

    @Test
    void afterTheRetrievalFinishesTheSameObjectIsNoLongerAccepted() throws Exception {
        receiver.expect(UID_REQUESTED);
        assertEquals(Status.Success, send(UID_REQUESTED, "%PDF-1.4 first".getBytes()));

        receiver.release(UID_REQUESTED, true);

        assertNotEquals(Status.Success, send(UID_REQUESTED, "%PDF-1.4 replay".getBytes()));
        assertEquals(0, regularFilesUnder(storage));
    }
}
