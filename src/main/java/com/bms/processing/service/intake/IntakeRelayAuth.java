package com.bms.processing.service.intake;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 10202026 Who may deliver events: the holder of a bearer token whose SHA-256 digest is listed in {@code prism.intake.relay.token-sha256}
 * (several, separated by commas or spaces, so a new token can be introduced before the old one is retired). The server holds only digests,
 * never a token; a token is made with a random generator on the machine that runs the relay agent and only its digest is configured here.
 * Compared in constant time. With no digest configured nothing is accepted. {@code prism.intake.relay.allowed-addresses} optionally limits the
 * client addresses (exact match; empty means any).
 */
@Component
public class IntakeRelayAuth {

    private static final Pattern HEX64 = Pattern.compile("^[0-9a-f]{64}$");

    private final List<byte[]> digests = new ArrayList<>();
    private final Set<String> allowedAddresses;

    public IntakeRelayAuth(
            @Value("${prism.intake.relay.token-sha256:}") String tokenDigests,
            @Value("${prism.intake.relay.allowed-addresses:}") String allowedAddresses
    ) {
        for (String candidate : tokenDigests.split("[,;\\s]+")) {
            String hex = candidate.trim().toLowerCase(Locale.ROOT);

            if (HEX64.matcher(hex).matches()) {
                digests.add(HexFormat.of().parseHex(hex));
            }
        }

        this.allowedAddresses = Set.copyOf(java.util.Arrays.stream(allowedAddresses.split("[,;\\s]+")).map(String::trim).filter(s -> !s.isEmpty()).toList());
    }

    /** Whether any credential is configured at all. */
    public boolean configured() {
        return !digests.isEmpty();
    }

    public boolean addressAllowed(String remoteAddress) {
        return allowedAddresses.isEmpty() || allowedAddresses.contains(remoteAddress);
    }

    /** True when the presented token hashes to one of the configured digests. Takes the same time whichever digest matches or none does. */
    public boolean accepts(String token) {
        if (token == null || token.isBlank() || token.length() > 512) {
            return false;
        }

        byte[] presented;

        try {
            presented = MessageDigest.getInstance("SHA-256").digest(token.trim().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }

        boolean match = false;

        for (byte[] digest : digests) {
            match |= MessageDigest.isEqual(digest, presented);
        }

        return match;
    }

    /** The digest to configure for a token (used by the documentation example and by tests). */
    public static String digestOf(String token) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(token.trim().getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException(ex);
        }
    }
}
