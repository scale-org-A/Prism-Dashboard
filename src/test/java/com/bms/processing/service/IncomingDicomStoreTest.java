package com.bms.processing.service;

import com.bms.processing.service.IncomingDicomStore.RejectedObjectException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IncomingDicomStoreTest {

    private static final String UID_A = "1.2.826.0.1.3680043.8.498.1";
    private static final String UID_B = "1.2.826.0.1.3680043.8.498.2";

    @TempDir
    Path sandbox;

    private Path incoming;
    private IncomingDicomStore store;

    @BeforeEach
    void setUp() {
        incoming = sandbox.resolve("incoming");
        store = new IncomingDicomStore(incoming, 1024);
    }

    private static ByteArrayInputStream bytes(String text) {
        return new ByteArrayInputStream(text.getBytes(StandardCharsets.UTF_8));
    }

    private long fileCount(Path dir) throws IOException {
        if (!Files.exists(dir)) {
            return 0;
        }
        try (Stream<Path> files = Files.list(dir)) {
            return files.count();
        }
    }

    @Test
    void uidsMustBeWellFormedDottedNumbers() {
        assertTrue(IncomingDicomStore.isValidUid(UID_A));
        assertTrue(IncomingDicomStore.isValidUid("1"));

        for (String bad : new String[]{null, "", " ", "1..2", ".1", "1.", "a.b", "1.2/3", "../1", "..\\1.2",
                "1.2.3\u0000", "1.2 .3", "1".repeat(65)}) {
            assertFalse(IncomingDicomStore.isValidUid(bad), "should be rejected: " + bad);
        }
    }

    @Test
    void anExpectedObjectIsStoredUnderItsUidAndCanBeAwaited() throws Exception {
        store.expect(UID_A);

        Path stored = store.store(UID_A, bytes("synthetic dicom"));

        assertEquals(incoming.resolve(UID_A + ".dcm"), stored);
        assertEquals("synthetic dicom", Files.readString(stored));
        assertEquals(Optional.of(stored), store.await(UID_A, 1, TimeUnit.SECONDS));
    }

    @Test
    void anObjectThatWasNotRequestedIsRefusedAndNothingIsWritten() throws Exception {
        assertThrows(RejectedObjectException.class, () -> store.store(UID_A, bytes("unsolicited")));

        store.expect(UID_A);
        assertThrows(RejectedObjectException.class, () -> store.store(UID_B, bytes("different object")),
                "only the announced UID is accepted");

        assertEquals(0, fileCount(incoming), "nothing may be left behind, not even temporary files");
    }

    @Test
    void pathTraversalThroughTheUidIsImpossible() throws Exception {
        for (String evil : new String[]{"../../evil", "..\\..\\evil", "/etc/passwd", "C:\\Windows\\evil", "1.2/../../x"}) {
            assertThrows(IllegalArgumentException.class, () -> store.expect(evil));
            assertThrows(RejectedObjectException.class, () -> store.store(evil, bytes("x")));
        }

        try (Stream<Path> everything = Files.walk(sandbox)) {
            List<Path> outside = everything.filter(Files::isRegularFile).toList();
            assertTrue(outside.isEmpty(), "no file may be created anywhere: " + outside);
        }
    }

    @Test
    void oversizedObjectsAreRefusedAndCleanedUp() throws Exception {
        store.expect(UID_A);

        assertThrows(RejectedObjectException.class, () -> store.store(UID_A, bytes("x".repeat(2000))));

        assertEquals(0, fileCount(incoming));
        assertEquals(Optional.empty(), store.await(UID_A, 10, TimeUnit.MILLISECONDS), "nothing arrived");
    }

    @Test
    void awaitingTimesOutWithEmptyAndUnknownUidsGiveEmpty() throws Exception {
        store.expect(UID_A);

        assertEquals(Optional.empty(), store.await(UID_A, 20, TimeUnit.MILLISECONDS));
        assertEquals(Optional.empty(), store.await(UID_B, 20, TimeUnit.MILLISECONDS));
        assertEquals(Optional.empty(), store.await(null, 20, TimeUnit.MILLISECONDS));
    }

    @Test
    void concurrentRetrievalsStayIndependent() throws Exception {
        store.expect(UID_A);
        store.expect(UID_B);

        Path a = store.store(UID_A, bytes("patient A report"));
        Path b = store.store(UID_B, bytes("patient B report"));

        assertEquals("patient A report", Files.readString(store.await(UID_A, 1, TimeUnit.SECONDS).orElseThrow()));
        assertEquals("patient B report", Files.readString(store.await(UID_B, 1, TimeUnit.SECONDS).orElseThrow()));
        assertFalse(a.equals(b));
    }

    @Test
    void releasingRemovesTheExpectationAndOptionallyTheFile() throws Exception {
        store.expect(UID_A);
        Path stored = store.store(UID_A, bytes("contains demographics"));

        store.release(UID_A, true);

        assertFalse(Files.exists(stored), "received DICOM carries patient data and must not linger");
        assertThrows(RejectedObjectException.class, () -> store.store(UID_A, bytes("late duplicate")),
                "after release the object is no longer accepted");
    }
}
