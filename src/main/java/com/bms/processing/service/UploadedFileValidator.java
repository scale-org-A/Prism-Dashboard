package com.bms.processing.service;

import java.util.Locale;

/**
 * Checks that an uploaded file really is what its extension claims, and cleans its display name.
 *
 * The extension allow-list alone is not enough: "report.pdf" can contain anything. These checks look at the
 * first bytes. They do not make an unsafe file safe (that is what never rendering uploads inline, storing under
 * generated names, and serving by extension are for), but they stop mislabeled content from being stored.
 */
public final class UploadedFileValidator {

    /** Number of leading bytes inspected. */
    public static final int HEADER_BYTES = 8192;

    private static final int DISPLAY_NAME_MAX = 255;

    private UploadedFileValidator() {
    }

    /** @return null if the header is acceptable for the extension, otherwise a user-readable reason */
    public static String check(String extension, byte[] header) {
        String ext = extension == null ? "" : extension.toLowerCase(Locale.ROOT);

        boolean ok = switch (ext) {
            case "pdf" -> startsWith(header, '%', 'P', 'D', 'F', '-');
            case "png" -> startsWith(header, 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A);
            case "jpg", "jpeg" -> startsWith(header, 0xFF, 0xD8, 0xFF);
            case "docx", "xlsx" -> startsWith(header, 'P', 'K', 0x03, 0x04);
            case "csv" -> isPlainText(header);
            // extensions added to the allow-list without a signature rule are accepted as configured
            default -> true;
        };

        return ok ? null : "The file content does not match its ." + ext + " type.";
    }

    /** A display name safe to store and show: no path parts, no control characters, bounded length. */
    public static String cleanDisplayName(String name) {
        if (name == null) {
            return "file";
        }

        String cleaned = name.replace('\\', '/');
        cleaned = cleaned.substring(cleaned.lastIndexOf('/') + 1);

        StringBuilder safe = new StringBuilder();

        for (char c : cleaned.toCharArray()) {
            safe.append(Character.isISOControl(c) ? '_' : c);
        }

        String result = safe.toString().trim();

        if (result.isEmpty() || result.equals(".") || result.equals("..")) {
            return "file";
        }

        if (result.length() > DISPLAY_NAME_MAX) {
            String ext = extensionOf(result);
            int keep = DISPLAY_NAME_MAX - (ext == null ? 0 : ext.length() + 1);
            result = result.substring(0, Math.max(1, keep)) + (ext == null ? "" : "." + ext);
        }

        return result;
    }

    public static String extensionOf(String filename) {
        if (filename == null) {
            return null;
        }

        int dot = filename.lastIndexOf('.');

        return dot < 0 || dot == filename.length() - 1 ? null : filename.substring(dot + 1);
    }

    private static boolean startsWith(byte[] header, int... expected) {
        if (header == null || header.length < expected.length) {
            return false;
        }

        for (int i = 0; i < expected.length; i++) {
            if ((header[i] & 0xFF) != expected[i]) {
                return false;
            }
        }

        return true;
    }

    private static boolean isPlainText(byte[] header) {
        if (header == null) {
            return false;
        }

        for (byte b : header) {
            if (b == 0) {
                return false;
            }
        }

        return true;
    }
}
