package com.bms.processing.service;

import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.repository.PatientFileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PatientFileUploadTest {

    @TempDir
    Path storage;

    private PatientFileRepository repository;
    private CaseRecordService cases;
    private PatientFileService service;

    @BeforeEach
    void setUp() {
        repository = mock(PatientFileRepository.class);
        cases = mock(CaseRecordService.class);
        CurrentUserService user = mock(CurrentUserService.class);
        when(user.getUsername()).thenReturn("uploader");
        when(repository.save(any(PatientFileEntity.class))).thenAnswer(i -> i.getArgument(0));

        // 1 MB limit keeps the oversize case cheap
        service = new PatientFileService(repository, cases, user, "pdf,png,jpg,jpeg,docx,xlsx,csv", 1);
    }

    private static InputStream stream(byte[] bytes) {
        return new ByteArrayInputStream(bytes);
    }

    private static byte[] pdf() {
        return "%PDF-1.4\nsynthetic".getBytes(StandardCharsets.ISO_8859_1);
    }

    private long storedFiles() throws IOException {
        Path root = storage.resolve("patient-files");
        if (!Files.exists(root)) {
            return 0;
        }
        try (Stream<Path> files = Files.walk(root)) {
            return files.filter(Files::isRegularFile).count();
        }
    }

    @Test
    void aValidUploadIsStoredUnderAGeneratedNameWithTheCleanedDisplayName() throws Exception {
        PatientFileEntity saved = service.saveManualFile(7L, "C:\\fakepath\\Lab Report.PDF", "application/pdf",
                -1, stream(pdf()), storage.toString());

        assertEquals("Lab Report.PDF", saved.getOriginalFileName());
        assertTrue(saved.getFileName().matches("[0-9a-f-]{36}\\.pdf"), saved.getFileName());
        assertEquals(pdf().length, saved.getFileSize(), "size is what was actually received");
        assertEquals("uploader", saved.getUploadedBy());
        assertTrue(Files.exists(Path.of(saved.getStoragePath())));
        assertTrue(Path.of(saved.getStoragePath()).startsWith(storage.resolve("patient-files").resolve("7")));
        assertEquals(1, storedFiles(), "no temporary files may remain");
    }

    @Test
    void contentThatDoesNotMatchTheExtensionIsRejectedAndLeavesNothing() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "report.pdf", "application/pdf", -1, stream("<html><script>alert(1)</script></html>".getBytes()), storage.toString()));
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "photo.png", "image/png", -1, stream(pdf()), storage.toString()));
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "sheet.csv", "text/csv", -1, stream(new byte[]{'a', ',', 0, 'b'}), storage.toString()));

        assertEquals(0, storedFiles());
        verify(repository, never()).save(any());
    }

    @Test
    void sizeIsEnforcedOnTheBytesReceivedNotOnTheDeclaredSize() throws Exception {
        byte[] big = new byte[2 * 1024 * 1024];
        System.arraycopy("%PDF-1.4".getBytes(), 0, big, 0, 8);

        // a client claiming a tiny size (or none) cannot get past the limit
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "big.pdf", "application/pdf", 10, stream(big), storage.toString()));
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "big.pdf", "application/pdf", big.length, stream(big), storage.toString()));

        assertEquals(0, storedFiles(), "an oversized upload must not leave a partial file");
    }

    @Test
    void emptyFilesDisallowedExtensionsAndMissingNamesAreRejected() throws Exception {
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "empty.pdf", null, 0, stream(new byte[0]), storage.toString()));
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "run.exe", null, 5, stream("MZ...".getBytes()), storage.toString()));
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "no-extension", null, 5, stream(pdf()), storage.toString()));
        assertThrows(IllegalArgumentException.class, () -> service.saveManualFile(
                7L, "  ", null, 5, stream(pdf()), storage.toString()));

        assertEquals(0, storedFiles());
    }

    @Test
    void hostileFileNamesNeverInfluenceTheStoragePath() throws Exception {
        PatientFileEntity saved = service.saveManualFile(7L, "../../../etc/passwd.pdf", null, -1,
                stream(pdf()), storage.toString());

        assertEquals("passwd.pdf", saved.getOriginalFileName());
        assertTrue(Path.of(saved.getStoragePath()).startsWith(storage.resolve("patient-files").resolve("7")));
        assertFalse(Path.of(saved.getStoragePath()).toString().contains("passwd"));
    }

    @Test
    void patientsPendingDeletionCannotReceiveFiles() throws Exception {
        doThrow(new InvalidWorkflowTransitionException("This patient is pending deletion and cannot be modified. Restore the patient first."))
                .when(cases).requireActiveCase(7L);

        assertThrows(InvalidWorkflowTransitionException.class, () -> service.saveManualFile(
                7L, "a.pdf", null, 5, stream(pdf()), storage.toString()));
        assertEquals(0, storedFiles());
    }

    @Test
    void aDatabaseFailureDoesNotLeaveAnOrphanFile() throws Exception {
        when(repository.save(any(PatientFileEntity.class))).thenThrow(new IllegalStateException("db down"));

        assertThrows(IllegalStateException.class, () -> service.saveManualFile(
                7L, "a.pdf", null, 5, stream(pdf()), storage.toString()));

        assertEquals(0, storedFiles(), "a stored file with no database row would be unfindable and undeletable");
    }

    @Test
    void validatorChecksSignaturesAndCleansNames() {
        assertNull(UploadedFileValidator.check("pdf", pdf()));
        assertNull(UploadedFileValidator.check("jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0}));
        assertNull(UploadedFileValidator.check("docx", new byte[]{'P', 'K', 3, 4, 0}));
        assertNull(UploadedFileValidator.check("csv", "a,b\n1,2".getBytes()));
        assertEquals("The file content does not match its .png type.", UploadedFileValidator.check("png", pdf()));

        assertEquals("file", UploadedFileValidator.cleanDisplayName(null));
        assertEquals("file", UploadedFileValidator.cleanDisplayName(".."));
        assertEquals("a_b.pdf", UploadedFileValidator.cleanDisplayName("a\u0007b.pdf"));
        assertEquals(255, UploadedFileValidator.cleanDisplayName("x".repeat(400) + ".pdf").length());
        assertTrue(UploadedFileValidator.cleanDisplayName("x".repeat(400) + ".pdf").endsWith(".pdf"));
    }
}
