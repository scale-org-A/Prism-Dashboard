package com.bms.processing.service.sla;

import com.bms.processing.model.PatientStatus;

import java.time.Instant;

/** A case entered {@code to} at {@code at}. {@code from} is null for the creation of the case or when it is not known. */
public record Transition(PatientStatus from, PatientStatus to, Instant at, Provenance provenance) {
}
