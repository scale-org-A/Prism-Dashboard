package com.bms.processing.service.protocol;

import java.util.Locale;

/**
 * Case-insensitive wildcard matching with {@code *} (any run of characters, including none) and {@code ?} (exactly one).
 * Deliberately not a regular expression: protocol patterns are typed by administrators, and a wildcard matcher with
 * this algorithm cannot be made to take exponential time by a hostile or careless pattern.
 */
public final class Wildcard {

    private Wildcard() {
    }

    public static boolean matches(String pattern, String value) {
        if (pattern == null || value == null) {
            return false;
        }

        String p = pattern.trim().toLowerCase(Locale.ROOT);
        String v = value.trim().toLowerCase(Locale.ROOT);

        int pi = 0;
        int vi = 0;
        int star = -1;
        int mark = 0;

        while (vi < v.length()) {
            if (pi < p.length() && (p.charAt(pi) == '?' || p.charAt(pi) == v.charAt(vi))) {
                pi++;
                vi++;
            } else if (pi < p.length() && p.charAt(pi) == '*') {
                star = pi++;
                mark = vi;
            } else if (star >= 0) {
                pi = star + 1;
                vi = ++mark;
            } else {
                return false;
            }
        }

        while (pi < p.length() && p.charAt(pi) == '*') {
            pi++;
        }

        return pi == p.length();
    }
}
