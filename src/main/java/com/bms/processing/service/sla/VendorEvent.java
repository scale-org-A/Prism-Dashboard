package com.bms.processing.service.sla;

import com.bms.processing.model.ThirdPartyStatus;
import com.bms.processing.model.Vendor;

import java.time.Instant;

public record VendorEvent(Vendor vendor, ThirdPartyStatus from, ThirdPartyStatus to, Instant at, Provenance provenance) {
}
