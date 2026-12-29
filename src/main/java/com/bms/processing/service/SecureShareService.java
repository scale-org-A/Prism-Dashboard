package com.bms.processing.service;

import com.bms.processing.entity.CaseRecordEntity;
import com.bms.processing.entity.CaseSecureShareEntity;
import com.bms.processing.entity.PatientFileEntity;
import com.bms.processing.repository.CaseSecureShareRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.mail.MailException;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Base64;
import java.util.HexFormat;
import java.util.List;
import java.util.Set;

/**
 * External (unauthenticated) file sharing.
 *
 * Security properties:
 * <ul>
 *   <li>Links carry a 256-bit random token; only its SHA-256 is stored.</li>
 *   <li>Every request re-validates the share (revoked, locked, expired, download budget,
 *       patient pending deletion), so revoking a share also ends sessions that already verified.</li>
 *   <li>The emailed code is single-use, expires, is limited per code, limited cumulatively per share
 *       (the share locks), and re-issuing is rate limited. Failure counters are committed even though an
 *       exception is thrown ({@code noRollbackFor}); otherwise the limits would silently never apply.</li>
 *   <li>Logs and audit entries never contain codes, tokens, recipient addresses, or patient names.</li>
 * </ul>
 */
@Service
public class SecureShareService {

    private static final Logger log = LoggerFactory.getLogger(SecureShareService.class);

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    static final int ACCESS_CODE_LENGTH = 6;
    /** Wrong guesses allowed against a single issued code. */
    static final int ACCESS_CODE_MAX_ATTEMPTS = 5;
    /** Wrong guesses allowed over the whole life of a share before it locks. */
    static final int MAX_TOTAL_FAILED_ATTEMPTS = 15;
    static final Duration ACCESS_CODE_TTL = Duration.ofMinutes(10);
    static final Duration ACCESS_CODE_RESEND_COOLDOWN = Duration.ofSeconds(60);
    static final Duration ACCESS_CODE_SEND_WINDOW = Duration.ofHours(1);
    static final int ACCESS_CODE_MAX_SENDS_PER_WINDOW = 5;

    private static final String EXTERNAL_ACTOR_PREFIX = "share:";

    private final BCryptPasswordEncoder passwordEncoder =
            new BCryptPasswordEncoder();

    private final CaseSecureShareRepository repository;
    private final EmailService emailService;
    private final AuditEventService auditEventService;
    private final Clock clock;
    private final String externalBaseUrl;
    private final org.springframework.context.ApplicationEventPublisher events;

    public SecureShareService(
            CaseSecureShareRepository repository,
            EmailService emailService,
            AuditEventService auditEventService,
            Clock clock,
            @Value("${prism.external-base-url}") String externalBaseUrl,
            org.springframework.context.ApplicationEventPublisher events
    ) {
        this.repository = repository;
        this.emailService = emailService;
        this.auditEventService = auditEventService;
        this.clock = clock;
        this.externalBaseUrl = externalBaseUrl;
        this.events = events;
    }

    // ------------------------------------------------------------------ internal (staff) operations

    @Transactional
    // 10162026 BMS may also share the files of an order that Prism handed over (see OrderShareAccess)
    @PreAuthorize("hasAnyRole('ADMIN','USER') or (@orderShares.mayShare(authentication, #caseRecord, #files) and #createdBy == authentication.name)")
    public CreatedSecureShare createShare(
            CaseRecordEntity caseRecord,
            String recipientName,
            String recipientEmail,
            Set<PatientFileEntity> files,
            LocalDateTime expiresAt,
            boolean allowView,
            boolean allowDownload,
            Integer maxDownloads,
            String createdBy
    ) {
        if (caseRecord == null || caseRecord.getId() == null) {
            throw new IllegalArgumentException("A valid case is required.");
        }

        if (caseRecord.isPendingDeletion()) {
            throw new IllegalArgumentException("Files cannot be shared for a patient pending deletion.");
        }

        if (recipientName == null || recipientName.isBlank()) {
            throw new IllegalArgumentException("Recipient name is required.");
        }

        if (recipientEmail == null || recipientEmail.isBlank()) {
            throw new IllegalArgumentException("Recipient email is required.");
        }

        if (files == null || files.isEmpty()) {
            throw new IllegalArgumentException(
                    "At least one file must be selected."
            );
        }

        if (expiresAt == null || !expiresAt.isAfter(now())) {
            throw new IllegalArgumentException(
                    "Expiration must be in the future."
            );
        }

        if (maxDownloads != null && maxDownloads < 1) {
            throw new IllegalArgumentException(
                    "Maximum downloads must be at least 1."
            );
        }

        // allows for only the patient file specified to be shared and never another pt - updated 08252026
        for (PatientFileEntity file : files) {
            if (file.getCaseRecordId() == null
                    || !file.getCaseRecordId().equals(caseRecord.getId())) {

                throw new IllegalArgumentException(
                        "All shared files must belong to the selected case."
                );
            }
        }

        String rawToken = generateToken();

        CaseSecureShareEntity share = new CaseSecureShareEntity();

        share.setCaseRecord(caseRecord);
        share.setRecipientName(recipientName.trim());
        share.setRecipientEmail(recipientEmail.trim().toLowerCase());

        // raw token is never stored
        share.setTokenHash(hashToken(rawToken));

        share.setAllowView(allowView);
        share.setAllowDownload(allowDownload);

        share.setExpiresAt(expiresAt);
        share.setMaxDownloads(maxDownloads);
        share.setDownloadCount(0);

        share.setCreatedBy(createdBy);
        share.setCreatedAt(now());

        share.setFiles(files);

        CaseSecureShareEntity saved = repository.save(share);

        auditEventService.logEvent(
                caseRecord.getId(),
                "SECURE_SHARE_CREATED",
                "Secure share " + saved.getId() + " created with " + files.size() + " file(s), expires "
                        + expiresAt.toLocalDate(),
                null,
                null,
                createdBy,
                false
        );

        // rawToken here is returned exactly once so that the app can build the ext url - 08252026
        return new CreatedSecureShare(saved, rawToken);
    }

    /**
     * Creates a share and emails the link. If the email cannot be sent, the share is revoked again,
     * so a link nobody received never stays active, and the caller gets a clear failure.
     */
    @PreAuthorize("hasAnyRole('ADMIN','USER') or (@orderShares.mayShare(authentication, #caseRecord, #files) and #createdBy == authentication.name)")
    public CreatedSecureShare createAndSendShare(
            CaseRecordEntity caseRecord,
            String recipientName,
            String recipientEmail,
            Set<PatientFileEntity> files,
            LocalDateTime expiresAt,
            boolean allowView,
            boolean allowDownload,
            Integer maxDownloads,
            String createdBy
    ) {
        CreatedSecureShare created = createShare(
                caseRecord, recipientName, recipientEmail, files, expiresAt,
                allowView, allowDownload, maxDownloads, createdBy
        );

        try {
            sendShareLink(created);
        } catch (SecureShareDeliveryException ex) {
            revokeShare(created.share().getId(), createdBy);
            throw ex;
        }

        return created;
    }

    @Transactional
    @PreAuthorize("hasAnyRole('ADMIN','USER') or (@orderShares.mayRevoke(authentication, #shareId) and #revokedBy == authentication.name)")
    public void revokeShare(Long shareId, String revokedBy) {
        CaseSecureShareEntity share = repository.findById(shareId)
                .orElseThrow(() ->
                        new IllegalArgumentException(
                                "Secure share not found."
                        )
                );

        if (share.getRevokedAt() == null) {
            share.setRevokedAt(now());
            repository.save(share);

            auditEventService.logEvent(
                    caseIdOf(share),
                    "SECURE_SHARE_REVOKED",
                    "Secure share " + shareId + " revoked",
                    "ACTIVE",
                    "REVOKED",
                    revokedBy,
                    false
            );
        }
    }

    @Transactional(readOnly = true)
    @PreAuthorize("hasAnyRole('ADMIN','USER')")
    public List<CaseSecureShareEntity> findByCase(
            CaseRecordEntity caseRecord
    ) {
        if (caseRecord == null || caseRecord.getId() == null) {
            return List.of();
        }

        return repository
                .findByCaseRecordIdOrderByCreatedAtDesc(
                        caseRecord.getId()
                );
    }

    public boolean isActive(CaseSecureShareEntity share) {
        if (share == null) {
            return false;
        }

        if (share.getRevokedAt() != null || share.getLockedAt() != null) {
            return false;
        }

        if (share.getExpiresAt() == null
                || !share.getExpiresAt().isAfter(now())) {
            return false;
        }

        return share.getMaxDownloads() == null
                || share.getDownloadCount() < share.getMaxDownloads();
    }

    /** Human-readable state for administrators. */
    public String describeStatus(CaseSecureShareEntity share) {
        if (share.getRevokedAt() != null) {
            return "Revoked";
        }

        if (share.getLockedAt() != null) {
            return "Locked";
        }

        if (share.getExpiresAt() == null || !share.getExpiresAt().isAfter(now())) {
            return "Expired";
        }

        if (share.getMaxDownloads() != null
                && share.getDownloadCount() >= share.getMaxDownloads()) {
            return "Download limit reached";
        }

        return "Active";
    }

    public String buildShareUrl(String rawToken) {
        String baseUrl = externalBaseUrl.endsWith("/")
                ? externalBaseUrl.substring(
                        0,
                        externalBaseUrl.length() - 1
                )
                : externalBaseUrl;

        return baseUrl + "/share/" + rawToken;
    }

    public void sendShareLink(
            CreatedSecureShare created
    ) {
        String shareUrl =
                buildShareUrl(created.rawToken());

        CaseSecureShareEntity share =
                created.share();

        try {
            emailService.sendSecureShareLink(
                    share.getRecipientEmail(),
                    share.getRecipientName(),
                    shareUrl,
                    share.getExpiresAt()
            );
        } catch (MailException ex) {
            log.warn("Secure share {} link email failed: {}", share.getId(), ex.getClass().getSimpleName());
            events.publishEvent(new DomainEvents.SecureShareDeliveryFailed(share.getId(), share.getCaseRecord().getId(), share.getCreatedBy()));
            throw new SecureShareDeliveryException(
                    "The share link email could not be sent. The share was not activated.",
                    ex
            );
        }
    }

    // ------------------------------------------------------------------ external (recipient) operations

    @Transactional(readOnly = true)
    public CaseSecureShareEntity validateToken(String rawToken) {
        if (rawToken == null || rawToken.isBlank()) {
            throw new SecureShareAccessException(
                    "Invalid secure share."
            );
        }

        String tokenHash = hashToken(rawToken);

        CaseSecureShareEntity share = repository
                .findByTokenHash(tokenHash)
                .orElseThrow(() ->
                        new SecureShareAccessException(
                                "Invalid secure share."
                        )
                );

        validateShareAccess(share);

        return share;
    }

    /**
     * Issues and emails a fresh verification code. Limited by a resend cooldown and a per-hour cap.
     * Rolls back (no code is recorded) if the email cannot be delivered.
     */
    @Transactional
    public void sendAccessCode(String rawToken) {
        CaseSecureShareEntity share = validateToken(rawToken);
        LocalDateTime now = now();

        if (share.getAccessCodeSentAt() != null
                && now.isBefore(share.getAccessCodeSentAt().plus(ACCESS_CODE_RESEND_COOLDOWN))) {
            throw new SecureShareAccessException(
                    "A code was just sent. Please wait a minute before requesting another."
            );
        }

        if (share.getAccessCodeWindowStart() == null
                || !now.isBefore(share.getAccessCodeWindowStart().plus(ACCESS_CODE_SEND_WINDOW))) {
            share.setAccessCodeWindowStart(now);
            share.setAccessCodeSendCount(0);
        }

        if (share.getAccessCodeSendCount() >= ACCESS_CODE_MAX_SENDS_PER_WINDOW) {
            throw new SecureShareAccessException(
                    "Too many codes have been requested. Please try again later."
            );
        }

        String code = String.format(
                "%0" + ACCESS_CODE_LENGTH + "d",
                SECURE_RANDOM.nextInt(1_000_000)
        );

        share.setAccessCodeHash(passwordEncoder.encode(code));
        share.setAccessCodeExpiresAt(now.plus(ACCESS_CODE_TTL));
        share.setAccessCodeAttempts(0);
        share.setVerifiedAt(null);
        share.setAccessCodeSentAt(now);
        share.setAccessCodeSendCount(share.getAccessCodeSendCount() + 1);

        repository.save(share);

        try {
            emailService.sendSecureShareAccessCode(
                    share.getRecipientEmail(),
                    share.getRecipientName(),
                    code
            );
        } catch (MailException ex) {
            log.warn("Secure share {} verification email failed: {}", share.getId(), ex.getClass().getSimpleName());
            events.publishEvent(new DomainEvents.SecureShareDeliveryFailed(share.getId(), share.getCaseRecord().getId(), share.getCreatedBy()));
            throw new SecureShareDeliveryException(
                    "The verification code could not be sent. Please try again later.",
                    ex
            );
        }
    }

    /**
     * Checks a submitted code. {@code noRollbackFor} is essential: the failed-attempt counter and the lock
     * must be committed even though this method then throws.
     */
    @Transactional(noRollbackFor = SecureShareAccessException.class)
    public CaseSecureShareEntity verifyAccessCode(
            String rawToken,
            String accessCode
    ) {
        CaseSecureShareEntity share = validateToken(rawToken);
        LocalDateTime now = now();

        if (accessCode == null || accessCode.isBlank()) {
            throw new SecureShareAccessException(
                    "Verification code is required."
            );
        }

        if (share.getAccessCodeHash() == null
                || share.getAccessCodeExpiresAt() == null) {
            throw new SecureShareAccessException(
                    "A verification code has not been requested."
            );
        }

        if (share.getAccessCodeExpiresAt().isBefore(now)) {
            clearAccessCode(share);
            repository.save(share);

            throw new SecureShareAccessException(
                    "Verification code has expired. Request a new code."
            );
        }

        int attempts = share.getAccessCodeAttempts() == null
                ? 0
                : share.getAccessCodeAttempts();

        if (attempts >= ACCESS_CODE_MAX_ATTEMPTS) {
            clearAccessCode(share);
            repository.save(share);

            throw new SecureShareAccessException(
                    "Too many verification attempts. Request a new code."
            );
        }

        if (!passwordEncoder.matches(
                accessCode.trim(),
                share.getAccessCodeHash()
        )) {
            share.setAccessCodeAttempts(attempts + 1);
            share.setTotalFailedAttempts(share.getTotalFailedAttempts() + 1);

            if (share.getTotalFailedAttempts() >= MAX_TOTAL_FAILED_ATTEMPTS) {
                share.setLockedAt(now);
                clearAccessCode(share);

                auditEventService.logEvent(
                        caseIdOf(share),
                        "SECURE_SHARE_LOCKED",
                        "Secure share " + share.getId() + " locked after repeated wrong verification codes",
                        "ACTIVE",
                        "LOCKED",
                        EXTERNAL_ACTOR_PREFIX + share.getId(),
                        false
                );
            }

            repository.save(share);

            throw new SecureShareAccessException(
                    "Invalid verification code."
            );
        }

        // Single use: a correct code cannot be replayed.
        clearAccessCode(share);
        share.setVerifiedAt(now);

        CaseSecureShareEntity saved = repository.save(share);

        auditEventService.logEvent(
                caseIdOf(share),
                "SECURE_SHARE_VERIFIED",
                "Recipient verified for secure share " + share.getId(),
                null,
                null,
                EXTERNAL_ACTOR_PREFIX + share.getId(),
                false
        );

        return saved;
    }

    @Transactional(readOnly = true)
    public boolean isVerified(CaseSecureShareEntity share) {
        return share != null
                && share.getVerifiedAt() != null;
    }

    @Transactional(readOnly = true)
    public PatientFileEntity getAuthorizedFile(
            CaseSecureShareEntity share,
            Long fileId
    ) {
        if (share == null || fileId == null) {
            throw new SecureShareAccessException(
                    "File is not available."
            );
        }

        validateShareAccess(share);

        // Membership of this exact share is the only source of truth: a file id that is not part of the
        // share (including other files of the same patient) is never served.
        return repository.findFileInShare(share.getId(), fileId)
                .orElseThrow(() ->
                        new SecureShareAccessException(
                                "File is not available through this share."
                        )
                );
    }

    @Transactional(readOnly = true)
    public List<PatientFileEntity> listFiles(CaseSecureShareEntity share) {
        validateShareAccess(share);
        return repository.findFilesByShareId(share.getId());
    }

    /**
     * Counts a download under a row lock so concurrent requests cannot exceed the download limit.
     */
    @Transactional(noRollbackFor = SecureShareAccessException.class)
    public void recordDownload(CaseSecureShareEntity share, Long fileId) {
        CaseSecureShareEntity locked = repository.findByIdForUpdate(share.getId())
                .orElseThrow(() -> new SecureShareAccessException("Invalid secure share."));

        validateShareAccess(locked);

        locked.setDownloadCount(locked.getDownloadCount() == null ? 1 : locked.getDownloadCount() + 1);
        locked.setLastAccessedAt(now());

        repository.save(locked);

        auditEventService.logEvent(
                caseIdOf(locked),
                "SECURE_SHARE_DOWNLOAD",
                "File " + fileId + " downloaded through secure share " + locked.getId(),
                null,
                null,
                EXTERNAL_ACTOR_PREFIX + locked.getId(),
                false
        );
    }

    // ------------------------------------------------------------------ internals

    private void validateShareAccess(CaseSecureShareEntity share) {
        if (share.getRevokedAt() != null) {
            throw new SecureShareAccessException(
                    "This secure share has been revoked."
            );
        }

        if (share.getLockedAt() != null) {
            throw new SecureShareAccessException(
                    "This secure share has been locked. Contact the sender."
            );
        }

        if (share.getExpiresAt() == null
                || !share.getExpiresAt().isAfter(now())) {
            throw new SecureShareAccessException(
                    "This secure share has expired."
            );
        }

        if (share.getMaxDownloads() != null
                && share.getDownloadCount() != null
                && share.getDownloadCount() >= share.getMaxDownloads()) {

            throw new SecureShareAccessException(
                    "This secure share is no longer available."
            );
        }

        // Queried by share id so a detached/lazy case reference is never touched.
        if (repository.existsByIdAndCaseDeletionStatus(
                share.getId(),
                CaseRecordEntity.DELETION_PENDING)) {
            throw new SecureShareAccessException(
                    "This secure share is no longer available."
            );
        }
    }

    // Resolved by query so detached shares (lazy case reference) work outside a session.
    private Long caseIdOf(CaseSecureShareEntity share) {
        return repository.findCaseRecordId(share.getId());
    }

    private void clearAccessCode(CaseSecureShareEntity share) {
        share.setAccessCodeHash(null);
        share.setAccessCodeExpiresAt(null);
        share.setAccessCodeAttempts(0);
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private String generateToken() {
        byte[] bytes = new byte[32];
        SECURE_RANDOM.nextBytes(bytes);

        return Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(bytes);
    }

    private String hashToken(String rawToken) {
        try {
            MessageDigest digest =
                    MessageDigest.getInstance("SHA-256");

            byte[] hash = digest.digest(
                    rawToken.getBytes(StandardCharsets.UTF_8)
            );

            return HexFormat.of().formatHex(hash);

        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(
                    "SHA-256 is unavailable.",
                    e
            );
        }
    }

    public record CreatedSecureShare(
            CaseSecureShareEntity share,
            String rawToken
    ) {
    }
}
