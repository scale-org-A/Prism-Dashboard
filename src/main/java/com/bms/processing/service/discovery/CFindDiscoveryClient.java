package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.service.DicomTimeouts;
import com.bms.processing.service.discovery.DiscoveryException.Kind;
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
import org.dcm4che3.net.pdu.AAssociateRJ;
import org.dcm4che3.net.pdu.AAssociateRQ;
import org.dcm4che3.net.pdu.PresentationContext;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;

/**
 * Lists studies and the series of a study with a Study Root C-FIND, for archives without DICOMweb. Read-only.
 *
 * C-FIND has no paging, so a study query is for ONE study date and is cancelled once {@code maxResults + 1} matches
 * arrive; the extra match is how truncation is detected without asking the archive for everything. A series query is
 * for one study (its UID is validated first) and is bounded the same way.
 */
@Component
public class CFindDiscoveryClient implements StudyDiscoveryClient, SeriesMetadataClient {

    private static final DateTimeFormatter DA = DateTimeFormatter.BASIC_ISO_DATE;

    private final DicomConfigRepository configRepository;

    public CFindDiscoveryClient(DicomConfigRepository configRepository) {
        this.configRepository = configRepository;
    }

    @Override
    public String methodName() {
        return "CFIND";
    }

    /** One query on an open association. */
    private interface Query<T> {
        T run(Association association) throws Exception;
    }

    @Override
    public StudyListing listStudies(DicomDiscoveryEndpointEntity endpoint, LocalDate studyDate, int maxResults)
            throws DiscoveryException {
        return withAssociation(endpoint, association -> {
            Attributes keys = new Attributes();
            keys.setString(Tag.QueryRetrieveLevel, VR.CS, "STUDY");
            keys.setString(Tag.StudyDate, VR.DA, DA.format(studyDate));

            if (endpoint.getModalityFilter() != null && !endpoint.getModalityFilter().isBlank()) {
                keys.setString(Tag.ModalitiesInStudy, VR.CS, endpoint.getModalityFilter().trim());
            } else {
                keys.setNull(Tag.ModalitiesInStudy, VR.CS);
            }

            for (int tag : new int[] {
                    Tag.StudyInstanceUID, Tag.PatientID, Tag.IssuerOfPatientID, Tag.PatientName, Tag.PatientBirthDate,
                    Tag.PatientSex, Tag.AccessionNumber, Tag.StudyTime, Tag.StudyDescription,
                    Tag.NumberOfStudyRelatedSeries, Tag.NumberOfStudyRelatedInstances}) {
                keys.setNull(tag, org.dcm4che3.data.ElementDictionary.vrOf(tag, null));
            }

            List<Attributes> matches = find(association, keys, maxResults + 1);
            List<DiscoveredStudyData> studies = new ArrayList<>();

            for (Attributes data : matches) {
                if (data.getString(Tag.StudyInstanceUID) != null) {
                    studies.add(toStudy(data, studyDate));
                }
            }

            boolean truncated = studies.size() > maxResults;

            return new StudyListing(truncated ? new ArrayList<>(studies.subList(0, maxResults)) : studies, truncated);
        });
    }

    @Override
    public List<SeriesData> listSeries(DicomDiscoveryEndpointEntity endpoint, String studyInstanceUid) throws DiscoveryException {
        SeriesMetadataClient.requireUid(studyInstanceUid);

        return withAssociation(endpoint, association -> {
            Attributes keys = new Attributes();
            keys.setString(Tag.QueryRetrieveLevel, VR.CS, "SERIES");
            keys.setString(Tag.StudyInstanceUID, VR.UI, studyInstanceUid);

            // SequenceName is not a standard series-level return key: archives that do not index it simply leave it out,
            // and the validation then reports it as "not reported" instead of guessing.
            for (int tag : new int[] {
                    Tag.SeriesInstanceUID, Tag.SeriesNumber, Tag.Modality, Tag.SeriesDescription, Tag.ProtocolName,
                    Tag.SequenceName, Tag.Manufacturer, Tag.NumberOfSeriesRelatedInstances}) {
                keys.setNull(tag, org.dcm4che3.data.ElementDictionary.vrOf(tag, null));
            }

            List<Attributes> matches = find(association, keys, QidoRsDiscoveryClient.MAX_SERIES + 1);

            if (matches.size() > QidoRsDiscoveryClient.MAX_SERIES) {
                throw new DiscoveryException(Kind.PROTOCOL, "The study has more series than can be validated.");
            }

            Map<String, SeriesData> byUid = new LinkedHashMap<>();

            for (Attributes data : matches) {
                String uid = data.getString(Tag.SeriesInstanceUID);

                if (uid != null && !uid.isBlank()) {
                    byUid.putIfAbsent(uid, toSeries(data));
                }
            }

            return new ArrayList<>(byUid.values());
        });
    }

    // ------------------------------------------------------------------ association

    private List<Attributes> find(Association association, Attributes keys, int cancelAfter) throws Exception {
        // autoCancel: the SCU cancels the query itself after this many matches
        DimseRSP response = association.cfind(
                UID.StudyRootQueryRetrieveInformationModelFind,
                Priority.NORMAL,
                keys,
                UID.ImplicitVRLittleEndian,
                cancelAfter
        );

        List<Attributes> matches = new ArrayList<>();

        while (response.next()) {
            int status = response.getCommand().getInt(Tag.Status, -1);

            if (status == 0xFF00 || status == 0xFF01) {
                Attributes data = response.getDataset();

                if (data != null) {
                    matches.add(data);
                }
            } else if (status != 0) {
                if (status == 0xFE00) {
                    break; // cancelled by us after reaching the cap
                }

                throw new DiscoveryException(Kind.UNAVAILABLE,
                        "The archive answered the C-FIND with status 0x" + Integer.toHexString(status) + ".");
            }
        }

        return matches;
    }

    private <T> T withAssociation(DicomDiscoveryEndpointEntity endpoint, Query<T> query) throws DiscoveryException {
        if (endpoint.getDicomConfigId() == null) {
            throw new DiscoveryException(Kind.CONFIGURATION, "No DICOM configuration is selected for C-FIND.");
        }

        DicomConfigEntity config = configRepository.findById(endpoint.getDicomConfigId())
                .orElseThrow(() -> new DiscoveryException(Kind.CONFIGURATION, "The selected DICOM configuration no longer exists."));

        if (config.getRemoteHost() == null || config.getRemotePort() == null
                || config.getRemoteAeTitle() == null || config.getLocalAeTitle() == null) {
            throw new DiscoveryException(Kind.CONFIGURATION, "The DICOM configuration is incomplete.");
        }

        Association association = null;
        ExecutorService executor = Executors.newSingleThreadExecutor();
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

        try {
            Device device = new Device("prism-discovery-device");
            device.setExecutor(executor);
            device.setScheduledExecutor(scheduler);

            ApplicationEntity localAe = new ApplicationEntity(config.getLocalAeTitle());
            Connection local = DicomTimeouts.apply(new Connection());
            Connection remote = new Connection();
            remote.setHostname(config.getRemoteHost());
            remote.setPort(config.getRemotePort());

            device.addConnection(local);
            device.addApplicationEntity(localAe);
            localAe.addConnection(local);

            AAssociateRQ request = new AAssociateRQ();
            request.setCallingAET(config.getLocalAeTitle());
            request.setCalledAET(config.getRemoteAeTitle());
            request.addPresentationContext(new PresentationContext(
                    1, UID.StudyRootQueryRetrieveInformationModelFind, UID.ImplicitVRLittleEndian));

            association = localAe.connect(local, remote, request);

            return query.run(association);

        } catch (DiscoveryException ex) {
            throw ex;
        } catch (UnknownHostException | ConnectException ex) {
            throw new DiscoveryException(Kind.UNREACHABLE, "The archive could not be reached.", ex);
        } catch (SocketTimeoutException ex) {
            throw new DiscoveryException(Kind.TIMEOUT, "The archive did not answer in time.", ex);
        } catch (AAssociateRJ ex) {
            throw new DiscoveryException(Kind.AUTH,
                    "The archive rejected the association; check the AE titles and that this system is a known client.", ex);
        } catch (IOException ex) {
            throw new DiscoveryException(Kind.UNREACHABLE, "The C-FIND association failed.", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new DiscoveryException(Kind.UNREACHABLE, "The C-FIND was interrupted.", ex);
        } catch (Exception ex) {
            throw new DiscoveryException(Kind.PROTOCOL, "The C-FIND failed (" + ex.getClass().getSimpleName() + ").", ex);
        } finally {
            if (association != null && association.isReadyForDataTransfer()) {
                try {
                    association.release();
                } catch (Exception ignored) {
                    // closing is best effort
                }
            }

            executor.shutdown();
            scheduler.shutdown();
        }
    }

    // ------------------------------------------------------------------ mapping

    private static DiscoveredStudyData toStudy(Attributes data, LocalDate requestedDate) {
        String[] modalities = data.getStrings(Tag.ModalitiesInStudy);
        int series = data.getInt(Tag.NumberOfStudyRelatedSeries, -1);
        int instances = data.getInt(Tag.NumberOfStudyRelatedInstances, -1);

        return new DiscoveredStudyData(
                data.getString(Tag.StudyInstanceUID),
                blankToNull(data.getString(Tag.PatientID)),
                blankToNull(data.getString(Tag.IssuerOfPatientID)),
                blankToNull(data.getString(Tag.PatientName)),
                QidoRsDiscoveryClient.date(data.getString(Tag.PatientBirthDate)),
                blankToNull(data.getString(Tag.PatientSex)),
                blankToNull(data.getString(Tag.AccessionNumber)),
                studyDateOf(data, requestedDate),
                blankToNull(data.getString(Tag.StudyTime)),
                blankToNull(data.getString(Tag.StudyDescription)),
                modalities == null || modalities.length == 0 ? null : String.join(",", modalities),
                series < 0 ? null : series,
                instances < 0 ? null : instances
        );
    }

    private static SeriesData toSeries(Attributes data) {
        int number = data.getInt(Tag.SeriesNumber, Integer.MIN_VALUE);
        int instances = data.getInt(Tag.NumberOfSeriesRelatedInstances, -1);

        return new SeriesData(
                data.getString(Tag.SeriesInstanceUID),
                number == Integer.MIN_VALUE ? null : number,
                blankToNull(data.getString(Tag.Modality)),
                blankToNull(data.getString(Tag.SeriesDescription)),
                blankToNull(data.getString(Tag.ProtocolName)),
                blankToNull(data.getString(Tag.SequenceName)),
                blankToNull(data.getString(Tag.Manufacturer)),
                instances < 0 ? null : instances
        );
    }

    private static LocalDate studyDateOf(Attributes data, LocalDate requestedDate) {
        LocalDate reported = QidoRsDiscoveryClient.date(data.getString(Tag.StudyDate));

        return reported != null ? reported : requestedDate;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}
