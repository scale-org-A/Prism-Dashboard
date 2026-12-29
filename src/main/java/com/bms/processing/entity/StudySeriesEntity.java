package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;

import java.time.Instant;

/** What the archive reported about one series of a discovered study. A null field means "not reported", not "empty". */
@Entity
@Table(name = "study_series")
public class StudySeriesEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "study_id", nullable = false)
    private Long studyId;

    @Column(name = "series_instance_uid", nullable = false, length = 128)
    private String seriesInstanceUid;

    @Column(name = "series_number")
    private Integer seriesNumber;

    @Column(length = 16)
    private String modality;

    @Column(name = "series_description", length = 255)
    private String seriesDescription;

    @Column(name = "protocol_name", length = 255)
    private String protocolName;

    @Column(name = "sequence_name", length = 100)
    private String sequenceName;

    @Column(length = 100)
    private String manufacturer;

    @Column(name = "instance_count")
    private Integer instanceCount;

    @Column(name = "fetched_at", nullable = false)
    private Instant fetchedAt;

    public Long getId() { return id; }

    public Long getStudyId() { return studyId; }

    public void setStudyId(Long studyId) { this.studyId = studyId; }

    public String getSeriesInstanceUid() { return seriesInstanceUid; }

    public void setSeriesInstanceUid(String seriesInstanceUid) { this.seriesInstanceUid = seriesInstanceUid; }

    public Integer getSeriesNumber() { return seriesNumber; }

    public void setSeriesNumber(Integer seriesNumber) { this.seriesNumber = seriesNumber; }

    public String getModality() { return modality; }

    public void setModality(String modality) { this.modality = modality; }

    public String getSeriesDescription() { return seriesDescription; }

    public void setSeriesDescription(String seriesDescription) { this.seriesDescription = seriesDescription; }

    public String getProtocolName() { return protocolName; }

    public void setProtocolName(String protocolName) { this.protocolName = protocolName; }

    public String getSequenceName() { return sequenceName; }

    public void setSequenceName(String sequenceName) { this.sequenceName = sequenceName; }

    public String getManufacturer() { return manufacturer; }

    public void setManufacturer(String manufacturer) { this.manufacturer = manufacturer; }

    public Integer getInstanceCount() { return instanceCount; }

    public void setInstanceCount(Integer instanceCount) { this.instanceCount = instanceCount; }

    public Instant getFetchedAt() { return fetchedAt; }

    public void setFetchedAt(Instant fetchedAt) { this.fetchedAt = fetchedAt; }
}
