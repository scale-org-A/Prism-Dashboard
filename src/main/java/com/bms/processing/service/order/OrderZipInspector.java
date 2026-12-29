package com.bms.processing.service.order;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Enumeration;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipFile;

/**
 * Checks an uploaded ZIP without ever extracting it. Only the file signature and the central directory (the list of
 * entries) are read, so nothing is written anywhere and nothing a hostile archive contains is executed or expanded.
 * The recipient receives the archive unchanged; these checks keep an obviously malformed or hostile one out of storage:
 *
 * <ul>
 *   <li>it starts with the ZIP signature and is a readable archive with at least one entry</li>
 *   <li>no entry name escapes its folder (parent segments, absolute paths, drive letters, NUL, control characters)</li>
 *   <li>the number of entries and the declared uncompressed size stay inside the limits (a compression bomb is
 *       refused up front)</li>
 * </ul>
 *
 * Messages never repeat an entry name: names can contain patient data.
 */
public final class OrderZipInspector {

    /** Limits for one archive. */
    public record Limits(int maxEntries, long maxUncompressedBytes) {
    }

    /** What the archive declares about itself. */
    public record Summary(int entries, long uncompressedBytes) {
    }

    private static final int MAX_NAME_LENGTH = 1024;

    private OrderZipInspector() {
    }

    /** @throws IllegalArgumentException with a message safe to show, when the archive must be refused */
    public static Summary inspect(Path zip, Limits limits) throws IOException {
        requireSignature(zip);

        int entries = 0;
        long declared = 0;

        try (ZipFile file = new ZipFile(zip.toFile())) {
            Enumeration<? extends ZipEntry> all = file.entries();

            while (all.hasMoreElements()) {
                ZipEntry entry = all.nextElement();

                if (++entries > limits.maxEntries()) {
                    throw new IllegalArgumentException("The ZIP contains too many files.");
                }

                String problem = unsafeName(entry.getName());

                if (problem != null) {
                    throw new IllegalArgumentException("The ZIP contains a file with an unsafe name (" + problem + ").");
                }

                long size = entry.getSize();

                if (size > 0) {
                    declared += size;

                    if (declared < 0 || declared > limits.maxUncompressedBytes()) {
                        throw new IllegalArgumentException("The ZIP expands to more than the allowed size.");
                    }
                }
            }
        } catch (ZipException ex) {
            throw new IllegalArgumentException("The file is not a valid ZIP archive.");
        }

        if (entries == 0) {
            throw new IllegalArgumentException("The ZIP is empty.");
        }

        return new Summary(entries, declared);
    }

    /** The reason a name cannot be accepted, or null when it is safe. */
    static String unsafeName(String name) {
        if (name == null || name.isEmpty()) {
            return "empty name";
        }

        if (name.length() > MAX_NAME_LENGTH) {
            return "name too long";
        }

        for (int i = 0; i < name.length(); i++) {
            if (name.charAt(i) < 0x20 || name.charAt(i) == 0x7f) {
                return "control character";
            }
        }

        if (name.startsWith("/") || name.startsWith("\\")) {
            return "absolute path";
        }

        if (name.length() >= 2 && name.charAt(1) == ':' && Character.isLetter(name.charAt(0))) {
            return "drive letter";
        }

        for (String part : name.split("[/\\\\]", -1)) {
            if (part.equals("..")) {
                return "parent folder";
            }
        }

        return null;
    }

    private static void requireSignature(Path zip) throws IOException {
        byte[] head = new byte[4];

        try (InputStream in = Files.newInputStream(zip)) {
            int read = in.readNBytes(head, 0, 4);

            // a non-empty archive starts with a local file header: PK 03 04
            if (read < 4 || head[0] != 'P' || head[1] != 'K' || head[2] != 3 || head[3] != 4) {
                throw new IllegalArgumentException("The file is not a ZIP archive.");
            }
        }
    }
}
