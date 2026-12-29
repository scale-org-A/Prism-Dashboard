package com.bms.processing.service;

import org.dcm4che3.net.Connection;

/**
 * Bounded network timeouts for every outgoing DICOM association. dcm4che defaults to waiting forever, which
 * would freeze the UI thread (and hold a worker) if an archive stops answering.
 */
public final class DicomTimeouts {

    public static final int CONNECT_MS = 10_000;
    public static final int ASSOCIATE_MS = 10_000;
    public static final int RESPONSE_MS = 30_000;
    /** C-FIND / C-MOVE can legitimately take longer: time allowed between response messages. */
    public static final int RETRIEVE_MS = 120_000;
    public static final int RELEASE_MS = 5_000;

    private DicomTimeouts() {
    }

    public static Connection apply(Connection local) {
        local.setConnectTimeout(CONNECT_MS);
        local.setRequestTimeout(ASSOCIATE_MS);
        local.setAcceptTimeout(ASSOCIATE_MS);
        local.setResponseTimeout(RESPONSE_MS);
        local.setRetrieveTimeout(RETRIEVE_MS);
        local.setReleaseTimeout(RELEASE_MS);
        return local;
    }
}
