package com.bms.processing.support;

import org.dcm4che3.data.Attributes;
import org.dcm4che3.data.Tag;
import org.dcm4che3.data.UID;
import org.dcm4che3.data.VR;
import org.dcm4che3.net.ApplicationEntity;
import org.dcm4che3.net.Association;
import org.dcm4che3.net.Connection;
import org.dcm4che3.net.Device;
import org.dcm4che3.net.TransferCapability;
import org.dcm4che3.net.pdu.PresentationContext;
import org.dcm4che3.net.service.BasicCEchoSCP;
import org.dcm4che3.net.service.BasicCFindSCP;
import org.dcm4che3.net.service.BasicQueryTask;
import org.dcm4che3.net.service.DicomServiceException;
import org.dcm4che3.net.service.DicomServiceRegistry;
import org.dcm4che3.net.service.QueryTask;

import java.io.IOException;
import java.net.ServerSocket;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * A real DICOM C-FIND (and C-ECHO) service on loopback, answering from a list of synthetic studies. It lets tests
 * exercise the real dcm4che association and query code without any archive.
 */
public final class TestCFindScp implements AutoCloseable {

    private final Device device;
    private final ExecutorService executor = Executors.newCachedThreadPool();
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
    private final int port;
    private final List<Attributes> studies = new ArrayList<>();
    private final List<Attributes> series = new ArrayList<>();
    private final AtomicInteger queries = new AtomicInteger();

    public TestCFindScp(String aeTitle, String... acceptedCallingAets) throws Exception {
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        device = new Device("test-cfind-scp");
        Connection connection = new Connection();
        connection.setHostname("127.0.0.1");
        connection.setPort(port);

        ApplicationEntity ae = new ApplicationEntity(aeTitle);
        ae.setAssociationAcceptor(true);

        if (acceptedCallingAets.length > 0) {
            ae.setAcceptedCallingAETitles(acceptedCallingAets);
        }

        ae.addTransferCapability(new TransferCapability(
                null, UID.StudyRootQueryRetrieveInformationModelFind, TransferCapability.Role.SCP, UID.ImplicitVRLittleEndian));
        ae.addTransferCapability(new TransferCapability(
                null, UID.Verification, TransferCapability.Role.SCP, UID.ImplicitVRLittleEndian));
        DicomServiceRegistry registry = new DicomServiceRegistry();
        registry.addDicomService(new BasicCEchoSCP());
        registry.addDicomService(new BasicCFindSCP(UID.StudyRootQueryRetrieveInformationModelFind) {
            @Override
            protected QueryTask calculateMatches(Association as, PresentationContext pc, Attributes rq, Attributes keys)
                    throws DicomServiceException {
                queries.incrementAndGet();

                boolean seriesLevel = "SERIES".equals(keys.getString(Tag.QueryRetrieveLevel));
                String date = keys.getString(Tag.StudyDate);
                String wantedStudy = keys.getString(Tag.StudyInstanceUID);
                Iterator<Attributes> matches = seriesLevel
                        ? series.stream().filter(s -> wantedStudy == null || wantedStudy.equals(s.getString(Tag.StudyInstanceUID))).toList().iterator()
                        : studies.stream().filter(s -> date == null || date.equals(s.getString(Tag.StudyDate))).toList().iterator();

                return new BasicQueryTask(as, pc, rq, keys) {
                    @Override
                    protected boolean hasMoreMatches() {
                        return matches.hasNext();
                    }

                    @Override
                    protected Attributes nextMatch() {
                        return matches.next();
                    }

                    @Override
                    protected Attributes adjust(Attributes match) {
                        Attributes response = new Attributes(match);
                        response.setString(Tag.QueryRetrieveLevel, VR.CS, seriesLevel ? "SERIES" : "STUDY");
                        return response;
                    }
                };
            }
        });

        device.addConnection(connection);
        device.addApplicationEntity(ae);
        ae.addConnection(connection);
        device.setDimseRQHandler(registry);
        device.setExecutor(executor);
        device.setScheduledExecutor(scheduler);
        device.bindConnections();
    }

    public int port() {
        return port;
    }

    public int queryCount() {
        return queries.get();
    }

    /** Adds a synthetic study. Counts are omitted when {@code instances} is null. */
    public TestCFindScp addStudy(String uid, String patientId, String name, String date, String accession,
                                 Integer series, Integer instances) {
        Attributes study = new Attributes();
        study.setString(Tag.StudyInstanceUID, VR.UI, uid);
        study.setString(Tag.PatientID, VR.LO, patientId);
        study.setString(Tag.PatientName, VR.PN, name);
        study.setString(Tag.PatientBirthDate, VR.DA, "19800101");
        study.setString(Tag.PatientSex, VR.CS, "F");
        study.setString(Tag.AccessionNumber, VR.SH, accession);
        study.setString(Tag.StudyDate, VR.DA, date);
        study.setString(Tag.StudyTime, VR.TM, "091500");
        study.setString(Tag.StudyDescription, VR.LO, "MRI BRAIN");
        study.setString(Tag.ModalitiesInStudy, VR.CS, "MR");

        if (series != null) {
            study.setInt(Tag.NumberOfStudyRelatedSeries, VR.IS, series);
        }

        if (instances != null) {
            study.setInt(Tag.NumberOfStudyRelatedInstances, VR.IS, instances);
        }

        studies.add(study);
        return this;
    }

    /** Adds a synthetic series to a study. Any attribute passed as null is left out, as an archive that does not report it would. */
    public TestCFindScp addSeries(String studyUid, String seriesUid, Integer number, String modality, String description,
                                  String protocolName, String sequenceName, String manufacturer, Integer instances) {
        Attributes s = new Attributes();
        s.setString(Tag.StudyInstanceUID, VR.UI, studyUid);
        s.setString(Tag.SeriesInstanceUID, VR.UI, seriesUid);

        if (number != null) {
            s.setInt(Tag.SeriesNumber, VR.IS, number);
        }

        if (modality != null) {
            s.setString(Tag.Modality, VR.CS, modality);
        }

        if (description != null) {
            s.setString(Tag.SeriesDescription, VR.LO, description);
        }

        if (protocolName != null) {
            s.setString(Tag.ProtocolName, VR.LO, protocolName);
        }

        if (sequenceName != null) {
            s.setString(Tag.SequenceName, VR.SH, sequenceName);
        }

        if (manufacturer != null) {
            s.setString(Tag.Manufacturer, VR.LO, manufacturer);
        }

        if (instances != null) {
            s.setInt(Tag.NumberOfSeriesRelatedInstances, VR.IS, instances);
        }

        series.add(s);
        return this;
    }

    @Override
    public void close() throws IOException {
        device.unbindConnections();
        executor.shutdownNow();
        scheduler.shutdownNow();
    }
}
