package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;

import java.time.LocalDate;
import java.util.List;

/**
 * Lists the studies an archive holds for one study date. Read-only: implementations only ever query.
 * Asking day by day keeps every request small and gives the poller a natural checkpoint.
 */
public interface StudyDiscoveryClient {

    /** Result of one listing. {@code truncated} means more studies exist than {@code maxResults}. */
    record StudyListing(List<DiscoveredStudyData> studies, boolean truncated) {
    }

    /** Short label stored with the endpoint after a successful poll: "QIDO" or "CFIND". */
    String methodName();

    StudyListing listStudies(DicomDiscoveryEndpointEntity endpoint, LocalDate studyDate, int maxResults)
            throws DiscoveryException;
}
