package com.bms.processing.model;

/** How an endpoint is asked for studies. DICOMweb is preferred; C-FIND is the fallback. */
public enum DiscoveryMethod {
    /** QIDO-RS first; if the DICOMweb service is unreachable or unsupported, fall back to Study Root C-FIND. */
    QIDO_THEN_CFIND,
    QIDO_ONLY,
    CFIND_ONLY
}
