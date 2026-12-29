package com.bms.processing.service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Receives DICOM objects from the network into a quarantine directory, safely.
 *
 * The archive is the only party that should send us anything, and only the objects a user just asked
 * for. So an object is accepted only if (1) its SOP Instance UID is well formed, which also makes it safe to
 * use in a file name, (2) a retrieval announced it with {@link #expect}, and (3) it is not larger than the limit.
 * Data is written to a temporary file and moved into place atomically, so a half-received object is never
 * visible as a complete one. Nothing is shared between retrievals: each is keyed by its own UID.
 */
public class IncomingDicomStore {

    /** DICOM UIDs are dot-separated numbers, at most 64 characters. Anything else is rejected. */
    private static final Pattern UID = Pattern.compile("^[0-9]+(\\.[0-9]+)*$");

    public static class RejectedObjectException extends IOException {
        public RejectedObjectException(String message) {
            super(message);
        }
    }

    private static final class Expectation {
        final CountDownLatch arrived = new CountDownLatch(1);
        volatile Path file;
    }

    private final Path directory;
    private final long maxBytes;
    private final ConcurrentHashMap<String, Expectation> expected = new ConcurrentHashMap<>();

    public IncomingDicomStore(Path directory, long maxBytes) {
        this.directory = directory.toAbsolutePath().normalize();
        this.maxBytes = maxBytes;
    }

    public static boolean isValidUid(String uid) {
        return uid != null && uid.length() <= 64 && UID.matcher(uid).matches();
    }

    /** Announces that an object with this UID is about to be sent by the archive. */
    public void expect(String sopInstanceUid) {
        if (!isValidUid(sopInstanceUid)) {
            throw new IllegalArgumentException("Invalid SOP Instance UID.");
        }

        expected.put(sopInstanceUid, new Expectation());
    }

    /** Stops expecting the object and optionally deletes what was received (it contains patient data). */
    public void release(String sopInstanceUid, boolean deleteFile) {
        if (sopInstanceUid == null) {
            return;
        }

        Expectation expectation = expected.remove(sopInstanceUid);

        if (deleteFile && expectation != null && expectation.file != null) {
            try {
                Files.deleteIfExists(expectation.file);
            } catch (IOException ignored) {
                // cleaned up with the quarantine directory sweep
            }
        }
    }

    /**
     * Stores an incoming object. Throws {@link RejectedObjectException} for anything unsolicited or malformed,
     * which the SCP turns into a DICOM failure status for the sender.
     */
    public Path store(String sopInstanceUid, InputStream data) throws IOException {
        if (!isValidUid(sopInstanceUid)) {
            throw new RejectedObjectException("Malformed SOP Instance UID.");
        }

        Expectation expectation = expected.get(sopInstanceUid);

        if (expectation == null) {
            throw new RejectedObjectException("Object was not requested.");
        }

        Files.createDirectories(directory);

        Path temp = Files.createTempFile(directory, "incoming-", ".part");

        try {
            copyLimited(data, temp);

            Path target = directory.resolve(sopInstanceUid + ".dcm").normalize();

            if (!target.startsWith(directory)) {
                throw new RejectedObjectException("Rejected target path.");
            }

            Files.move(temp, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);

            expectation.file = target;
            expectation.arrived.countDown();

            return target;

        } finally {
            Files.deleteIfExists(temp);
        }
    }

    /** Waits for a requested object to arrive; empty if it did not (or was never expected). */
    public Optional<Path> await(String sopInstanceUid, long timeout, TimeUnit unit) throws InterruptedException {
        Expectation expectation = sopInstanceUid == null ? null : expected.get(sopInstanceUid);

        if (expectation == null) {
            return Optional.empty();
        }

        expectation.arrived.await(timeout, unit);

        return Optional.ofNullable(expectation.file);
    }

    private void copyLimited(InputStream in, Path target) throws IOException {
        byte[] buffer = new byte[64 * 1024];
        long total = 0;

        try (var out = Files.newOutputStream(target)) {
            int read;

            while ((read = in.read(buffer)) != -1) {
                total += read;

                if (total > maxBytes) {
                    throw new RejectedObjectException("Object exceeds the maximum accepted size.");
                }

                out.write(buffer, 0, read);
            }
        }
    }
}
