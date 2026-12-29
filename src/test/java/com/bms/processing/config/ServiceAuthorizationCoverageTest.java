package com.bms.processing.config;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.config.BeanDefinition;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.core.type.filter.AnnotationTypeFilter;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.stereotype.Service;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Authorization is enforced in the service layer, so a public service method without {@code @PreAuthorize} is a method any
 * signed-in account could call. This test finds every public method of every {@code @Service} that has none and requires
 * each to be named below with the reason it is safe: an internal engine reached only through a secured method or a
 * background job, a pure helper, a writer that records on behalf of a secured caller, or part of the public share flow,
 * which authenticates by token and emailed code instead of by session.
 *
 * It fails in both directions: a new unprotected method fails until someone decides which kind it is, and an entry here
 * that has since been protected (or removed) fails until the list is tidied, so the list cannot go stale.
 *
 * A first run of this test found genuine gaps (audit and correction reads, the deletion check, a test-email sender); those
 * now carry @PreAuthorize and are not on the list.
 */
class ServiceAuthorizationCoverageTest {

    private static final String S = "com.bms.processing.service.";

    private static Map<String, String> allowed() {
        Map<String, String> a = new LinkedHashMap<>();

        // ---- writers and helpers used by secured callers and background jobs
        a.put(S + "discovery.StudyIngestService#ingestForReview", "called only by the intake relay job after a token-authenticated report; never creates a case or changes workflow status");
        a.put(S + "intake.IntakeRelayService#accept", "called only by IntakeRelayController after IntakeRelayFilter authenticated the bearer token; machine-to-machine, no user session");
        for (String m : new String[] {"logAdminAuditEvent", "logCaseAction", "logEvent", "logTimelineEvent"}) {
            a.put(S + "AuditEventService#" + m, "writes an audit record on behalf of a secured caller");
        }

        for (String m : new String[] {"canDownloadFiles", "canEdit", "canManageDicom", "canManageNotifications", "getActorId", "getOrganizationGroups",
                "getUserId", "getUsername", "isAdmin", "isBms", "isPrism", "isSystemAdmin", "isUser", "isViewer"}) {
            a.put(S + "CurrentUserService#" + m, "reads the caller's own authentication; changes and returns nothing else");
        }

        for (String m : new String[] {"onLogin", "record", "recordCurrentUser"}) {
            a.put(S + "UserDirectoryService#" + m, "records the signed-in person at login (name, roles snapshot); no patient data");
        }

        a.put("com.bms.processing.keycloak.KeycloakUserService#isConfigured", "reports whether the admin client is configured");
        a.put("com.bms.processing.keycloak.KeycloakUserService#managedRoles", "returns the configured role names");
        a.put(S + "DashboardPreferenceService#canPersist", "pure check whether the identity can store preferences");
        a.put(S + "DicomPdfExtractorService#extractPdf", "parses bytes already fetched by a secured retrieval");
        a.put(S + "EmailTemplateService#findByKey", "reads an email template (no patient data), used by the notification sender");
        a.put(S + "PatientFileService#getAllowedExtensions", "returns the upload configuration");
        a.put(S + "PatientFileService#getMaxSizeBytes", "returns the upload configuration");
        a.put(S + "PatientFileService#hasStoredFile", "existence check used by secured callers");

        // ---- the case workflow
        a.put(S + "CaseRecordService#isReadyToFinalize", "pure rule check on a record the caller already holds");
        a.put(S + "CaseRecordService#requireActiveCase", "guard used inside secured methods");
        a.put(S + "CaseRecordService#save", "deliberately throws: status changes go through explicit workflow methods");
        a.put(S + "CaseRecordService#updatePatientStatus", "deliberately throws: status changes go through explicit workflow methods");

        // ---- legacy group emails: sent by the workflow methods, which are secured
        for (String m : new String[] {"notifyCaseCompleted", "notifyCaseError", "notifyCaseFinalized", "notifyPatientCreated", "sendToGroup"}) {
            a.put(S + "NotificationService#" + m, "legacy group email raised by a secured workflow method; patient names only in the body, subjects are sanitised");
        }

        // ---- engines: reached only through a secured service or by a background job
        for (String m : new String[] {"sendEmail", "sendSecureShareAccessCode", "sendSecureShareLink", "sendTestEmail"}) {
            a.put(S + "EmailService#" + m, "mail transport for secured callers and the outbox dispatcher");
        }

        for (String m : new String[] {"countFailed", "countPending", "enqueue", "processDue", "processTasks", "requeueFailed"}) {
            a.put(S + "FileCleanupService#" + m, "cleanup of files already queued by a secured deletion; run by a job");
        }

        for (String m : new String[] {"awaitReceived", "expect", "getListeningAeTitle", "getListeningPort", "isRunning", "release", "startListener", "stop"}) {
            a.put(S + "DicomStoreScpService#" + m, "network receiver (announced objects only); used by the secured retrieval and start-up");
        }

        for (String m : new String[] {"dueEndpointIds", "pollEndpoint", "probe"}) {
            a.put(S + "discovery.StudyDiscoveryService#" + m, "engine: run by DiscoveryScheduler; people reach it through DiscoveryEndpointService");
        }

        for (String m : new String[] {"ingest", "reevaluateUnseen", "rematch"}) {
            a.put(S + "discovery.StudyIngestService#" + m, "engine: called by StudyDiscoveryService and the secured IncomingStudyService");
        }

        for (String m : new String[] {"check", "prune", "runDue"}) {
            a.put(S + "health.HealthMonitorService#" + m, "engine: run by HealthScheduler and by the SYSTEM_ADMIN-only SystemHealthService");
        }

        a.put(S + "notification.EmailOutboxService#enqueue", "queues generic text for the publisher and the legacy email path");
        a.put(S + "protocol.ProtocolValidationService#validateStudy", "engine: run by the job through SystemSecurity; people use the secured methods");

        // ---- the public secure-share flow: authenticated by token and emailed code, not by session
        for (String m : new String[] {"buildShareUrl", "describeStatus", "getAuthorizedFile", "isActive", "isVerified", "listFiles", "recordDownload",
                "sendAccessCode", "sendShareLink", "validateToken", "verifyAccessCode"}) {
            a.put(S + "SecureShareService#" + m, "recipient flow authenticated by token and one-time code (see SecureShareServiceTest); sendShareLink needs the creation result");
        }

        return a;
    }

    private static Set<String> unprotected() throws Exception {
        ClassPathScanningCandidateComponentProvider scanner = new ClassPathScanningCandidateComponentProvider(false);
        scanner.addIncludeFilter(new AnnotationTypeFilter(Service.class));

        Set<String> found = new TreeSet<>();

        for (BeanDefinition definition : scanner.findCandidateComponents("com.bms.processing")) {
            Class<?> type = Class.forName(definition.getBeanClassName());

            if (AnnotatedElementUtils.hasAnnotation(type, PreAuthorize.class)) {
                continue;
            }

            for (Method method : type.getDeclaredMethods()) {
                if (Modifier.isPublic(method.getModifiers()) && !Modifier.isStatic(method.getModifiers()) && !method.isSynthetic()
                        && !AnnotatedElementUtils.hasAnnotation(method, PreAuthorize.class)) {
                    found.add(type.getName() + "#" + method.getName());
                }
            }
        }

        return found;
    }

    @Test
    void everyUnprotectedPublicServiceMethodIsNamedWithAReason() throws Exception {
        Set<String> unlisted = new TreeSet<>(unprotected());
        unlisted.removeAll(allowed().keySet());

        assertTrue(unlisted.isEmpty(),
                "These public service methods have no @PreAuthorize and are not on the allowlist with a reason. "
                        + "Protect them, or add them to ServiceAuthorizationCoverageTest.allowed() if they are internal:\n  "
                        + String.join("\n  ", unlisted));
    }

    @Test
    void theAllowlistHasNoStaleEntries() throws Exception {
        Set<String> actual = unprotected();
        Set<String> stale = new TreeSet<>(allowed().keySet());
        stale.removeAll(actual);

        assertTrue(stale.isEmpty(),
                "These allowlist entries are no longer unprotected public methods (they were protected, renamed or removed). Remove them:\n  "
                        + String.join("\n  ", stale));
    }

    @Test
    void everyEntryHasAReasonThatSaysSomething() {
        Map<String, String> sorted = new TreeMap<>(allowed());

        sorted.forEach((method, reason) -> assertTrue(reason != null && reason.length() >= 15, method + " needs a real reason"));
        assertEquals(sorted.size(), allowed().size());
    }

    @Test
    void theFormerGapsAreNowProtected() throws Exception {
        for (String gap : new String[] {S + "AuditEventService#getCaseEvents", S + "AuditEventService#getRecentEvents",
                S + "CaseCorrectionService#findHistory", S + "CaseCorrectionService#findOpen", S + "CaseCorrectionService#summarize",
                S + "PatientDeletionService#findDeletionBlocker", S + "NotificationService#sendTestNotification"}) {
            assertTrue(!unprotected().contains(gap), gap + " must stay protected");
        }
    }
}
