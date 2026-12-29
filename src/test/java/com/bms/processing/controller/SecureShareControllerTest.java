package com.bms.processing.controller;

import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.service.SecureShareAccessException;
import com.bms.processing.service.SecureShareService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.startsWith;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class SecureShareControllerTest {

    @TempDir
    Path root;

    private SecureShareService service;
    private MockMvc mvc;
    private CaseSecureShareEntity share;
    private MockHttpSession verifiedSession;

    @BeforeEach
    void setUp() throws Exception {
        service = mock(SecureShareService.class);
        mvc = MockMvcBuilders
                .standaloneSetup(new SecureShareController(service, root.toString()))
                .build();

        share = new CaseSecureShareEntity();
        setId(share, 7L);
        share.setAllowView(true);
        share.setAllowDownload(true);

        when(service.validateToken("tok")).thenReturn(share);

        verifiedSession = new MockHttpSession();
        verifiedSession.setAttribute("secureShareVerified:7", LocalDateTime.now().plusMinutes(5));
    }

    @Test
    void unverifiedSessionsGetForbiddenAndNothingIsServedOrCounted() throws Exception {
        mvc.perform(get("/share/tok/files/1/download").session(new MockHttpSession()))
                .andExpect(status().isForbidden())
                .andExpect(content().string("Verification is required."));

        verify(service, never()).recordDownload(any(), any());
    }

    @Test
    void expiredVerificationSessionsAreRejected() throws Exception {
        var session = new MockHttpSession();
        session.setAttribute("secureShareVerified:7", LocalDateTime.now().minusSeconds(1));

        mvc.perform(get("/share/tok/files/1/view").session(session))
                .andExpect(status().isForbidden());
    }

    @Test
    void contentTypeComesFromTheExtensionNotTheClientSuppliedValue() throws Exception {
        Path pdf = Files.writeString(root.resolve("a.pdf"), "%PDF-1.4 synthetic");
        PatientFileEntity file = file(1L, pdf);
        file.setContentType("text/html"); // what a malicious uploader could have declared

        when(service.getAuthorizedFile(share, 1L)).thenReturn(file);

        mvc.perform(get("/share/tok/files/1/view").session(verifiedSession))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "application/pdf"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Cache-Control", containsString("no-store")));
    }

    @Test
    void nonPreviewableTypesCanOnlyBeDownloadedNeverRenderedInline() throws Exception {
        Path docx = Files.writeString(root.resolve("a.docx"), "synthetic");
        when(service.getAuthorizedFile(share, 2L)).thenReturn(file(2L, docx));

        mvc.perform(get("/share/tok/files/2/view").session(verifiedSession))
                .andExpect(status().isForbidden());

        mvc.perform(get("/share/tok/files/2/download").session(verifiedSession))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", startsWith("attachment")));
    }

    @Test
    void storedPathsOutsideTheStorageRootAreNeverServed() throws Exception {
        Path outside = Files.writeString(root.getParent().resolve("outside-" + System.nanoTime() + ".pdf"), "x");
        try {
            when(service.getAuthorizedFile(share, 3L)).thenReturn(file(3L, outside));

            mvc.perform(get("/share/tok/files/3/download").session(verifiedSession))
                    .andExpect(status().isForbidden());

            verify(service, never()).recordDownload(any(), any());
        } finally {
            Files.deleteIfExists(outside);
        }
    }

    @Test
    void missingFilesAreReportedWithoutCountingADownload() throws Exception {
        when(service.getAuthorizedFile(share, 4L)).thenReturn(file(4L, root.resolve("gone.pdf")));

        mvc.perform(get("/share/tok/files/4/download").session(verifiedSession))
                .andExpect(status().isForbidden());

        verify(service, never()).recordDownload(any(), any());
    }

    @Test
    void successfulDownloadIsCountedAfterTheFileIsResolved() throws Exception {
        Path pdf = Files.writeString(root.resolve("b.pdf"), "synthetic");
        when(service.getAuthorizedFile(share, 5L)).thenReturn(file(5L, pdf));

        mvc.perform(get("/share/tok/files/5/download").session(verifiedSession))
                .andExpect(status().isOk());

        verify(service).recordDownload(share, 5L);
    }

    @Test
    void viewIsRefusedWhenTheShareOnlyAllowsDownload() throws Exception {
        share.setAllowView(false);

        mvc.perform(get("/share/tok/files/1/view").session(verifiedSession))
                .andExpect(status().isForbidden());

        verify(service, never()).getAuthorizedFile(any(), any());
    }

    @Test
    void revokedSharesAnswerForbiddenEvenForPreviouslyVerifiedSessions() throws Exception {
        when(service.validateToken("tok"))
                .thenThrow(new SecureShareAccessException("This secure share has been revoked."));

        mvc.perform(get("/share/tok/files/1/download").session(verifiedSession))
                .andExpect(status().isForbidden())
                .andExpect(content().string("This secure share has been revoked."));
    }

    private PatientFileEntity file(Long id, Path path) throws Exception {
        PatientFileEntity file = new PatientFileEntity();
        setId(file, id);
        file.setOriginalFileName(path.getFileName().toString());
        file.setStoragePath(path.toString());
        return file;
    }

    private static void setId(Object entity, Long id) throws Exception {
        var field = entity.getClass().getDeclaredField("id");
        field.setAccessible(true);
        field.set(entity, id);
    }
}
