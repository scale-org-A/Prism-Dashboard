package com.bms.processing.entity;

import com.bms.processing.model.NotificationSeverity;
import jakarta.persistence.AttributeConverter;

/**
 * Stores a severity as its name and reads the pre-10202026 word WARNING as HIGH, so history written under the old scale loads without
 * any row being rewritten. Not auto-applied: the three columns that hold a severity name it explicitly.
 */
public class NotificationSeverityConverter implements AttributeConverter<NotificationSeverity, String> {

    @Override
    public String convertToDatabaseColumn(NotificationSeverity attribute) {
        return attribute == null ? null : attribute.name();
    }

    @Override
    public NotificationSeverity convertToEntityAttribute(String stored) {
        return NotificationSeverity.fromStored(stored);
    }
}
