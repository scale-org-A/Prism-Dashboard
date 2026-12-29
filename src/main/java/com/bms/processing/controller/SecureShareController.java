package com.bms.processing.controller;

import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.service.SecureShareAccessException;
import com.bms.processing.service.SecureShareDeliveryException;
import com.bms.processing.service.SecureShareService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpSession;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Controller;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Public endpoints for externally shared files. Authentication is the link token plus an emailed code;
 * every request re-validates the share, so revocation, expiry, locking and patient deletion take effect
 * immediately, including for sessions that were already verified.
 */
@Controller
@RequestMapping("/share")
public class SecureShareController {

    private static final Map<String, MediaType> CONTENT_TYPES = Map.of(
            "pdf", MediaType.APPLICATION_PDF,
            "jpg", MediaType.IMAGE_JPEG,
            "jpeg", MediaType.IMAGE_JPEG,
            "png", MediaType.IMAGE_PNG,
            "csv", MediaType.parseMediaType("text/csv"),
            "docx", MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            "xlsx", MediaType.parseMediaType(
                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
    );

    // Only these are ever rendered by the browser. Everything else is forced to download, so
    // uploaded content can never execute as HTML/script on the application's origin.
    private static final Set<String> INLINE_EXTENSIONS = Set.of("pdf", "jpg", "jpeg", "png");

    private static final long VERIFIED_SESSION_MINUTES = 15;

    private final SecureShareService secureShareService;
    private final Path storageRoot;

    public SecureShareController(
            SecureShareService secureShareService,
            @Value("${prism.files.storage-path}") String storagePath
    ) {
        this.secureShareService = secureShareService;
        this.storageRoot = Path.of(storagePath).toAbsolutePath().normalize();
    }

    // validate secure share link - updated 08252026
    @GetMapping("/{token}")
    public String openShare(
            @PathVariable String token,
            HttpSession session,
            Model model
    ) {
        try {
            CaseSecureShareEntity share =
                    secureShareService.validateToken(token);

            boolean verified =
                    isSessionVerified(
                            share.getId(),
                            session
                    );

            model.addAttribute("token", token);
            model.addAttribute("share", share);
            model.addAttribute("verified", verified);

            boolean codeSent = Boolean.TRUE.equals(
                    session.getAttribute(
                            "secureShareCodeSent_" + share.getId()
                    )
            );

            model.addAttribute("codeSent", codeSent);

            if (verified) {
                model.addAttribute(
                        "files",
                        secureShareService.listFiles(share)
                );
            }

            return "secure-share";

        } catch (SecureShareAccessException ex) {
            model.addAttribute(
                    "errorMessage",
                    ex.getMessage()
            );

            return "secure-share";
        }
    }

    // send secure share verification code- updated 08252026 after but not letting verification code being entered in access window
    @PostMapping("/{token}/code")
    public String sendCode(
            @PathVariable String token,
            HttpSession session,
            RedirectAttributes redirectAttributes
    ) {
        try {
            secureShareService.sendAccessCode(token);

            CaseSecureShareEntity share =
                    secureShareService.validateToken(token);

            session.setAttribute(
                    "secureShareCodeSent_" + share.getId(),
                    true
            );

            redirectAttributes.addFlashAttribute(
                    "successMessage",
                    "Verification code sent."
            );

        } catch (SecureShareAccessException | SecureShareDeliveryException ex) {
            redirectAttributes.addFlashAttribute(
                    "errorMessage",
                    ex.getMessage()
            );
        }

        return "redirect:/share/" + token;
    }

    // verify secure share verification code - updated 08252026
    @PostMapping("/{token}/verify")
    public String verifyCode(
            @PathVariable String token,
            @RequestParam String code,
            HttpServletRequest request,
            RedirectAttributes redirectAttributes
    ) {
        HttpSession session = request.getSession();

        try {
            CaseSecureShareEntity share =
                    secureShareService.verifyAccessCode(
                            token,
                            code
                    );

            // A new session id after the privilege change prevents session fixation.
            request.changeSessionId();
            session = request.getSession();

            session.setAttribute(
                    sessionKey(share.getId()),
                    LocalDateTime.now().plusMinutes(VERIFIED_SESSION_MINUTES)
            );

            redirectAttributes.addFlashAttribute(
                    "successMessage",
                    "Verification successful."
            );

            session.removeAttribute(
                    "secureShareCodeSent_" + share.getId()
            );

        } catch (SecureShareAccessException ex) {
            redirectAttributes.addFlashAttribute(
                    "errorMessage",
                    ex.getMessage()
            );

            redirectAttributes.addFlashAttribute(
                    "codeSent",
                    true
            );
        }

        return "redirect:/share/" + token;
    }

    //secure view endpoint - updated 08252026
    @GetMapping("/{token}/files/{fileId}/view")
    public ResponseEntity<Resource> viewFile(
            @PathVariable String token,
            @PathVariable Long fileId,
            HttpSession session
    ) {
        CaseSecureShareEntity share = authorize(token, session);

        if (!Boolean.TRUE.equals(share.getAllowView())) {
            throw new SecureShareAccessException(
                    "Viewing is not permitted for this share."
            );
        }

        PatientFileEntity file =
                secureShareService.getAuthorizedFile(
                        share,
                        fileId
                );

        String extension = extensionOf(file);

        if (!INLINE_EXTENSIONS.contains(extension)) {
            throw new SecureShareAccessException(
                    "This file type cannot be viewed online. Please download it instead."
            );
        }

        return fileResponse(file, extension, ContentDisposition.inline());
    }

    //secure download endpoint - updated 08252026
    @GetMapping("/{token}/files/{fileId}/download")
    public ResponseEntity<Resource> downloadFile(
            @PathVariable String token,
            @PathVariable Long fileId,
            HttpSession session
    ) {
        CaseSecureShareEntity share = authorize(token, session);

        if (!Boolean.TRUE.equals(share.getAllowDownload())) {
            throw new SecureShareAccessException(
                    "Downloading is not permitted for this share."
            );
        }

        PatientFileEntity file =
                secureShareService.getAuthorizedFile(
                        share,
                        fileId
                );

        // Resolve and check the file before counting the download.
        ResponseEntity<Resource> response =
                fileResponse(file, extensionOf(file), ContentDisposition.attachment());

        secureShareService.recordDownload(share, fileId);

        return response;
    }

    /** Valid token + verified session. Both are re-checked on every file request. */
    private CaseSecureShareEntity authorize(String token, HttpSession session) {
        CaseSecureShareEntity share =
                secureShareService.validateToken(token);

        if (!isSessionVerified(share.getId(), session)) {
            throw new SecureShareAccessException(
                    "Verification is required."
            );
        }

        return share;
    }

    private ResponseEntity<Resource> fileResponse(
            PatientFileEntity file,
            String extension,
            ContentDisposition.Builder disposition
    ) {
        Path path = file.getStoragePath() == null
                ? null
                : Path.of(file.getStoragePath()).toAbsolutePath().normalize();

        // Stored paths come from the database; never serve anything outside the storage root.
        if (path == null || !path.startsWith(storageRoot) || !Files.isRegularFile(path)
                || !Files.isReadable(path)) {
            throw new SecureShareAccessException("File is not available.");
        }

        String downloadName = file.getOriginalFileName() == null || file.getOriginalFileName().isBlank()
                ? "file"
                : file.getOriginalFileName();

        return ResponseEntity.ok()
                .header(
                        HttpHeaders.CONTENT_DISPOSITION,
                        disposition.filename(downloadName).build().toString()
                )
                .header(
                        HttpHeaders.CACHE_CONTROL,
                        "no-store, no-cache, must-revalidate, private"
                )
                .header("X-Content-Type-Options", "nosniff")
                .contentType(CONTENT_TYPES.getOrDefault(extension, MediaType.APPLICATION_OCTET_STREAM))
                .body(new FileSystemResource(path));
    }

    /** Type comes from the stored file's extension, never from the client-supplied content type. */
    private String extensionOf(PatientFileEntity file) {
        String name = file.getStoragePath() == null ? "" : file.getStoragePath();
        int dot = name.lastIndexOf('.');

        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    private String sessionKey(Long shareId) {
        return "secureShareVerified:" + shareId;
    }

    private boolean isSessionVerified(
            Long shareId,
            HttpSession session
    ) {
        Object value = session.getAttribute(
                sessionKey(shareId)
        );

        if (!(value instanceof LocalDateTime expiresAt)) {
            return false;
        }

        if (!expiresAt.isAfter(LocalDateTime.now())) {
            session.removeAttribute(
                    sessionKey(shareId)
            );

            return false;
        }

        return true;
    }

    /** File endpoints answer with a plain 403 instead of an error page; the reason is safe to show. */
    @ExceptionHandler(SecureShareAccessException.class)
    public ResponseEntity<String> handleAccessDenied(SecureShareAccessException ex) {
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .contentType(MediaType.TEXT_PLAIN)
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(ex.getMessage());
    }
}
