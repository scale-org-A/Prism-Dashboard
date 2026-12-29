package com.bms.processing.service.protocol;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTimeoutPreemptively;
import static org.junit.jupiter.api.Assertions.assertTrue;

class WildcardTest {

    @Test
    void anExactValueMatchesIgnoringCaseAndSurroundingSpaces() {
        assertTrue(Wildcard.matches("T1 MPRAGE", "t1 mprage"));
        assertTrue(Wildcard.matches("  T1 MPRAGE ", "T1 MPRAGE  "));
        assertFalse(Wildcard.matches("T1 MPRAGE", "T1 MPRAGE POST"));
    }

    @Test
    void starStandsForAnyRunOfCharactersIncludingNone() {
        assertTrue(Wildcard.matches("*MPRAGE*", "SAG T1 MPRAGE 1mm"));
        assertTrue(Wildcard.matches("T1*", "T1"));
        assertTrue(Wildcard.matches("*", "anything"));
        assertTrue(Wildcard.matches("*", ""));
        assertTrue(Wildcard.matches("a*b*c", "aXXbYYc"));
        assertFalse(Wildcard.matches("a*b*c", "aXXbYY"));
        assertFalse(Wildcard.matches("*MPRAGE", "MPRAGE POST"));
    }

    @Test
    void questionMarkStandsForExactlyOneCharacter() {
        assertTrue(Wildcard.matches("T?", "T1"));
        assertFalse(Wildcard.matches("T?", "T"));
        assertFalse(Wildcard.matches("T?", "T12"));
        assertTrue(Wildcard.matches("?*", "x"));
    }

    @Test
    void regularExpressionCharactersAreOrdinaryCharacters() {
        assertTrue(Wildcard.matches("T1 (post)", "t1 (POST)"));
        assertFalse(Wildcard.matches("T1.+", "T1abc"));
        assertTrue(Wildcard.matches("a.b", "A.B"));
        assertFalse(Wildcard.matches("a.b", "axb"));
    }

    @Test
    void nullsNeverMatch() {
        assertFalse(Wildcard.matches(null, "x"));
        assertFalse(Wildcard.matches("x", null));
        assertFalse(Wildcard.matches("*", null));
    }

    @Test
    void aHostilePatternCannotMakeMatchingSlow() {
        String pattern = "a*a*a*a*a*a*a*a*a*a*a*a*a*b";
        String value = "a".repeat(5000);

        assertTimeoutPreemptively(java.time.Duration.ofSeconds(2), () -> assertFalse(Wildcard.matches(pattern, value)));
    }
}
