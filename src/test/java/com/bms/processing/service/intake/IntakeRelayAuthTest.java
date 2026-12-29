package com.bms.processing.service.intake;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 10202026 The relay credential: only digests are configured, several may be accepted at once, an empty configuration accepts nothing. */
class IntakeRelayAuthTest {

    private static final String TOKEN = "relay-token-for-tests-0123456789abcdef";

    @Test
    void aTokenWhoseDigestIsConfiguredIsAcceptedAndNothingElseIs() {
        IntakeRelayAuth auth = new IntakeRelayAuth(IntakeRelayAuth.digestOf(TOKEN), "");

        assertTrue(auth.configured());
        assertTrue(auth.accepts(TOKEN));
        assertTrue(auth.accepts("  " + TOKEN + "  "), "surrounding spaces are not part of a token");
        assertFalse(auth.accepts(TOKEN + "x"));
        assertFalse(auth.accepts("wrong"));
        assertFalse(auth.accepts(null));
        assertFalse(auth.accepts(""));
        assertFalse(auth.accepts("x".repeat(600)), "an oversized value is refused before it is hashed");
    }

    @Test
    void theConfiguredValueIsTheDigestNotTheTokenSoPresentingTheDigestDoesNotWork() {
        String digest = IntakeRelayAuth.digestOf(TOKEN);
        IntakeRelayAuth auth = new IntakeRelayAuth(digest, "");

        assertFalse(auth.accepts(digest), "the stored digest is not itself a credential");
        assertEquals(64, digest.length());
    }

    @Test
    void severalDigestsAreAcceptedSoATokenCanBeRotatedWithoutDowntime() {
        IntakeRelayAuth auth = new IntakeRelayAuth(IntakeRelayAuth.digestOf("old-token") + ", " + IntakeRelayAuth.digestOf("new-token").toUpperCase(), "");

        assertTrue(auth.accepts("old-token"));
        assertTrue(auth.accepts("new-token"));
        assertFalse(auth.accepts("third-token"));
    }

    @Test
    void withoutAnyValidDigestNothingIsAcceptedAndItIsNotConfigured() {
        for (String configured : new String[] {"", "   ", "not-a-digest", "abc123", IntakeRelayAuth.digestOf("x").substring(1)}) {
            IntakeRelayAuth auth = new IntakeRelayAuth(configured, "");

            assertFalse(auth.configured(), configured);
            assertFalse(auth.accepts("x"), configured);
            assertFalse(auth.accepts(configured), "even the configured text itself is not a token");
        }
    }

    @Test
    void theAddressListLimitsWhoMayCallAndEmptyMeansAnyone() {
        assertTrue(new IntakeRelayAuth(IntakeRelayAuth.digestOf(TOKEN), "").addressAllowed("203.0.113.9"));

        IntakeRelayAuth limited = new IntakeRelayAuth(IntakeRelayAuth.digestOf(TOKEN), "10.0.0.5, 10.0.0.6");

        assertTrue(limited.addressAllowed("10.0.0.5"));
        assertTrue(limited.addressAllowed("10.0.0.6"));
        assertFalse(limited.addressAllowed("10.0.0.7"));
        assertFalse(limited.addressAllowed("10.0.0.50"), "exact match only");
    }
}
