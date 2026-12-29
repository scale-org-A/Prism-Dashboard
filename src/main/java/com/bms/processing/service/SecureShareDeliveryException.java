package com.bms.processing.service;

/**
 * An email could not be delivered. Deliberately separate from {@link SecureShareAccessException}:
 * this one rolls the surrounding transaction back (so no half-issued code or share survives),
 * whereas access failures must be committed so attempt counters persist.
 */
public class SecureShareDeliveryException extends RuntimeException {

    public SecureShareDeliveryException(String message, Throwable cause) {
        super(message, cause);
    }
}
