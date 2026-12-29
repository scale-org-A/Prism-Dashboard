package com.bms.processing.service.order;

import com.bms.processing.service.order.OrderZipInspector.Limits;
import com.bms.processing.service.order.OrderZipInspector.Summary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.Stream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The ZIP checks: the list of entries is read, nothing is ever extracted, hostile names and sizes are refused. */
class OrderZipInspectorTest {

    private static final Limits LIMITS = new Limits(1000, 10_000);

    @TempDir
    Path dir;

    private Path zip(String... names) throws IOException {
        Path file = dir.resolve("test.zip");

        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out, StandardCharsets.UTF_8)) {
            for (String name : names) {
                zip.putNextEntry(new ZipEntry(name));
                zip.write("synthetic content".getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }

        return file;
    }

    private String refusalOf(Path file) {
        return assertThrows(IllegalArgumentException.class, () -> OrderZipInspector.inspect(file, LIMITS)).getMessage();
    }

    @Test
    void anOrdinaryArchiveIsAcceptedAndDescribed() throws IOException {
        Summary summary = OrderZipInspector.inspect(zip("scan/001.dcm", "scan/002.dcm", "readme.txt"), LIMITS);

        assertEquals(3, summary.entries());
        assertEquals(3 * "synthetic content".length(), summary.uncompressedBytes());
    }

    @Test
    void namesThatLookSuspiciousButStayInsideTheirFolderAreAccepted() throws IOException {
        assertEquals(4, OrderZipInspector.inspect(zip("a..b/c", "dir/file..txt", "...", "my.folder/..hidden"), LIMITS).entries());
    }

    @Test
    void aFileThatIsNotAnArchiveIsRefusedWhateverItIsCalled() throws IOException {
        Path text = dir.resolve("note.zip");
        Files.writeString(text, "this is not a zip file");

        assertTrue(refusalOf(text).contains("not a ZIP"));

        Path empty = dir.resolve("empty.zip");
        Files.write(empty, new byte[0]);

        assertTrue(refusalOf(empty).contains("not a ZIP"));
    }

    @Test
    void anArchiveWithNoEntriesIsRefused() throws IOException {
        // the end-of-archive record alone: what an empty ZIP looks like
        Path empty = dir.resolve("none.zip");
        Files.write(empty, new byte[] {'P', 'K', 5, 6, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0});

        assertTrue(refusalOf(empty).contains("not a ZIP"), "it does not start with a file header, so it is not accepted as an archive");
    }

    @Test
    void anArchiveCutOffInTheMiddleIsRefused() throws IOException {
        byte[] whole = Files.readAllBytes(zip("scan/001.dcm", "scan/002.dcm"));
        Path cut = dir.resolve("cut.zip");
        Files.write(cut, java.util.Arrays.copyOf(whole, whole.length / 2));

        assertTrue(refusalOf(cut).contains("not a valid ZIP"));
    }

    @Test
    void namesThatWouldEscapeTheirFolderAreRefusedWithoutRepeatingTheName() throws IOException {
        for (String name : List.of("../evil.txt", "a/../../evil.txt", "..\\evil.txt", "a\\..\\..\\evil.txt", "/etc/evil.txt", "\\evil.txt",
                "C:\\evil.txt", "c:evil.txt", "ok/../../../evil.txt")) {
            Path file = zip("fine.txt", name);
            String message = refusalOf(file);

            assertTrue(message.contains("unsafe name"), name + " -> " + message);
            assertFalse(message.contains("evil"), "an entry name can hold patient data, so it is never echoed: " + message);
            Files.delete(file);
        }
    }

    @Test
    void controlCharactersAndAbsurdlyLongNamesAreRefused() throws IOException {
        assertTrue(refusalOf(zip("bad\u0000name.txt")).contains("unsafe name"));
        Files.delete(dir.resolve("test.zip"));
        assertTrue(refusalOf(zip("bad\nname.txt")).contains("unsafe name"));
        Files.delete(dir.resolve("test.zip"));
        assertTrue(refusalOf(zip("a".repeat(2000))).contains("unsafe name"));
    }

    @Test
    void tooManyEntriesAreRefused() throws IOException {
        Path file = zip("1.txt", "2.txt", "3.txt");

        assertEquals(3, OrderZipInspector.inspect(file, new Limits(3, 10_000)).entries());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> OrderZipInspector.inspect(file, new Limits(2, 10_000))).getMessage()
                .contains("too many files"));
    }

    @Test
    void anArchiveThatExpandsBeyondTheLimitIsRefusedBeforeAnythingIsExpanded() throws IOException {
        Path file = zip("1.txt", "2.txt", "3.txt"); // 3 x 17 bytes

        assertEquals(51, OrderZipInspector.inspect(file, new Limits(10, 51)).uncompressedBytes());
        assertTrue(assertThrows(IllegalArgumentException.class, () -> OrderZipInspector.inspect(file, new Limits(10, 50))).getMessage()
                .contains("expands"));
    }

    @Test
    void inspectingNeverWritesAnythingNextToTheArchive() throws IOException {
        Path file = zip("../evil.txt", "sub/ok.txt");
        List<String> before = listing();

        assertThrows(IllegalArgumentException.class, () -> OrderZipInspector.inspect(file, LIMITS));
        OrderZipInspector.inspect(zipClean(), LIMITS);

        assertEquals(before.stream().filter(n -> !n.equals("clean.zip")).toList(), listing().stream().filter(n -> !n.equals("clean.zip")).toList(),
                "no entry was extracted anywhere");
        assertFalse(Files.exists(dir.getParent().resolve("evil.txt")));
        assertFalse(Files.exists(dir.resolve("sub")));
    }

    @Test
    void theNameRuleReportsAReasonOrNull() {
        assertNull(OrderZipInspector.unsafeName("scan/001.dcm"));
        assertNotNull(OrderZipInspector.unsafeName(""));
        assertNotNull(OrderZipInspector.unsafeName(null));
        assertNotNull(OrderZipInspector.unsafeName(".."));
        assertNotNull(OrderZipInspector.unsafeName("x/.."));
    }

    private Path zipClean() throws IOException {
        Path file = dir.resolve("clean.zip");

        try (OutputStream out = Files.newOutputStream(file); ZipOutputStream zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("sub/ok.txt"));
            zip.write(1);
            zip.closeEntry();
        }

        return file;
    }

    private List<String> listing() throws IOException {
        try (Stream<Path> all = Files.walk(dir)) {
            return all.map(p -> dir.relativize(p).toString()).sorted().toList();
        }
    }
}
