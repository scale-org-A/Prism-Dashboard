package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.IdClass;
import jakarta.persistence.Table;

import java.io.Serializable;
import java.time.Instant;
import java.util.Objects;

/** 10202026 A distinct series of an arrival, so a repeated report of the same series is not counted as a new one. */
@Entity
@Table(name = "intake_relay_arrival_series")
@IdClass(IntakeRelayArrivalSeriesEntity.Key.class)
public class IntakeRelayArrivalSeriesEntity {

    public static class Key implements Serializable {
        private Long arrivalId;
        private String seriesInstanceUid;

        public Key() {
        }

        public Key(Long arrivalId, String seriesInstanceUid) {
            this.arrivalId = arrivalId;
            this.seriesInstanceUid = seriesInstanceUid;
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Key k && Objects.equals(arrivalId, k.arrivalId) && Objects.equals(seriesInstanceUid, k.seriesInstanceUid);
        }

        @Override
        public int hashCode() {
            return Objects.hash(arrivalId, seriesInstanceUid);
        }
    }

    @Id
    @Column(name = "arrival_id")
    private Long arrivalId;

    @Id
    @Column(name = "series_instance_uid", length = 64)
    private String seriesInstanceUid;

    @Column(name = "first_seen_at", nullable = false)
    private Instant firstSeenAt;

    public IntakeRelayArrivalSeriesEntity() {
    }

    public IntakeRelayArrivalSeriesEntity(Long arrivalId, String seriesInstanceUid, Instant firstSeenAt) {
        this.arrivalId = arrivalId;
        this.seriesInstanceUid = seriesInstanceUid;
        this.firstSeenAt = firstSeenAt;
    }

    public Long getArrivalId() {
        return arrivalId;
    }

    public String getSeriesInstanceUid() {
        return seriesInstanceUid;
    }

    public Instant getFirstSeenAt() {
        return firstSeenAt;
    }
}
