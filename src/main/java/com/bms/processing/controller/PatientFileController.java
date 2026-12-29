package com.bms.processing.controller;

import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.repository.PatientFileRepository;
import com.bms.processing.service.order.OrderFileService;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.*;

import java.nio.file.Files;
import java.nio.file.Path;

@RestController
@RequestMapping("/patient-files")
public class PatientFileController {

        private final PatientFileRepository repository;
        private final OrderFileService orderFileService;

        public PatientFileController(PatientFileRepository repository, OrderFileService orderFileService) {
                this.repository = repository;
                this.orderFileService = orderFileService;
        }

        @GetMapping("/{id}/view")
        public ResponseEntity<Resource> view(@PathVariable Long id) {

                PatientFileEntity file = repository.findById(id)
                        .orElseThrow();

                // 10162026 the ZIP files of a patient order are only ever downloaded (and the download is checked and audited)
                if (orderFileService.isOrderFile(id)) {
                        return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
                }

                Resource resource =
                        new FileSystemResource(Path.of(file.getStoragePath()));

                MediaType mediaType = resolveMediaType(file);

                return ResponseEntity.ok()
                        .header(
                                HttpHeaders.CONTENT_DISPOSITION,
                                ContentDisposition.inline()
                                        .filename(file.getOriginalFileName())
                                        .build()
                                        .toString()
                        )
                        .contentType(mediaType)
                        .body(resource);
        }

        @GetMapping("/{id}/download")
        public ResponseEntity<Resource> download(@PathVariable Long id) {

                PatientFileEntity file = repository.findById(id)
                        .orElseThrow();

                // 10162026 a file that belongs to a patient order follows the order's rules and is audited
                boolean orderFile;

                try {
                        orderFile = orderFileService.checkDownload(id);
                } catch (AccessDeniedException ex) {
                        return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
                }

                Path path = Path.of(file.getStoragePath());

                if (orderFile && !Files.isRegularFile(path)) {
                        return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
                }

                Resource resource =
                        new FileSystemResource(path);

                MediaType mediaType = orderFile ? MediaType.APPLICATION_OCTET_STREAM : resolveMediaType(file);

                return ResponseEntity.ok()
                        .header(
                                HttpHeaders.CONTENT_DISPOSITION,
                                ContentDisposition.attachment()
                                        .filename(file.getOriginalFileName())
                                        .build()
                                        .toString()
                        )
                        .header("X-Content-Type-Options", "nosniff")
                        .contentType(mediaType)
                        .body(resource);
        }

        private MediaType resolveMediaType(PatientFileEntity file) {

                if (file.getContentType() == null || file.getContentType().isBlank()) {
                return MediaType.APPLICATION_OCTET_STREAM;
                }

                try {
                return MediaType.parseMediaType(file.getContentType());
                } catch (IllegalArgumentException ex) {
                return MediaType.APPLICATION_OCTET_STREAM;
                }
        }
}
