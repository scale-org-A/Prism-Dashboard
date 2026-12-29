package com.bms.processing.service.discovery;

import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.model.DiscoveryMethod;
import com.bms.processing.model.QidoAuthType;

import java.net.InetAddress;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * The rules an endpoint configuration must satisfy before it is saved. Pure so it can be tested without a database.
 *
 * Security-relevant rules:
 * <ul>
 *   <li>Credentials are never stored, only the NAME of an environment variable, and that name must start with
 *       {@code PRISM_DISCOVERY_}. Without this a configurator could point a URL they control at any secret that
 *       happens to be in the environment ({@code PRISM_DB_PASSWORD}, ...) and have it sent as an Authorization header.</li>
 *   <li>The URL must be plain http(s) without embedded credentials, and may not target link-local addresses
 *       (cloud metadata services).</li>
 * </ul>
 */
public final class DiscoveryEndpointValidator {

    public static final String CREDENTIAL_PREFIX = "PRISM_DISCOVERY_";

    private static final Pattern CREDENTIAL_ENV = Pattern.compile("^" + CREDENTIAL_PREFIX + "[A-Z0-9_]{1,80}$");
    private static final Pattern MODALITY = Pattern.compile("^[A-Z]{2,16}$");

    private DiscoveryEndpointValidator() {
    }

    public static List<String> problems(DicomDiscoveryEndpointEntity e) {
        List<String> problems = new ArrayList<>();

        if (e.getName() == null || e.getName().isBlank()) {
            problems.add("A name is required.");
        } else if (e.getName().length() > 100) {
            problems.add("The name must be at most 100 characters.");
        }

        boolean usesQido = e.getMethod() == DiscoveryMethod.QIDO_ONLY || e.getMethod() == DiscoveryMethod.QIDO_THEN_CFIND;
        boolean usesCfind = e.getMethod() == DiscoveryMethod.CFIND_ONLY || e.getMethod() == DiscoveryMethod.QIDO_THEN_CFIND;

        if (e.getMethod() == null) {
            problems.add("A discovery method is required.");
        }

        if (usesQido) {
            if (e.getQidoBaseUrl() == null || e.getQidoBaseUrl().isBlank()) {
                problems.add("The DICOMweb (QIDO-RS) base URL is required for this method.");
            } else {
                String urlProblem = urlProblem(e.getQidoBaseUrl().trim());

                if (urlProblem != null) {
                    problems.add(urlProblem);
                }
            }
        }

        if (usesCfind && e.getDicomConfigId() == null) {
            problems.add("Choose the DICOM configuration whose host and AE titles C-FIND should use.");
        }

        QidoAuthType auth = e.getQidoAuthType() == null ? QidoAuthType.NONE : e.getQidoAuthType();
        String env = e.getQidoCredentialEnv() == null ? "" : e.getQidoCredentialEnv().trim();

        if (auth != QidoAuthType.NONE) {
            if (!CREDENTIAL_ENV.matcher(env).matches()) {
                problems.add("The credential must be given as the name of an environment variable that starts with "
                        + CREDENTIAL_PREFIX + " (capital letters, digits and underscores). The secret itself is never stored.");
            }
        } else if (!env.isEmpty()) {
            problems.add("A credential variable is only used with Basic or Bearer authentication.");
        }

        range(problems, "Poll interval (seconds)", e.getPollIntervalSeconds(), 60, 86_400);
        range(problems, "Look-back days", e.getLookbackDays(), 1, 30);
        range(problems, "Maximum catch-up days", e.getMaxCatchupDays(), 1, 60);
        range(problems, "Page size", e.getPageSize(), 10, 500);
        range(problems, "Maximum pages per cycle", e.getMaxPagesPerCycle(), 1, 100);
        range(problems, "Quiet period (seconds)", e.getQuietPeriodSeconds(), 60, 86_400);
        range(problems, "Required stable polls", e.getRequiredStablePolls(), 1, 10);
        range(problems, "Maximum stabilization (hours)", e.getMaxStabilizationHours(), 1, 168);
        range(problems, "Request timeout (seconds)", e.getRequestTimeoutSeconds(), 5, 120);

        if (e.getMaxCatchupDays() < e.getLookbackDays()) {
            problems.add("Maximum catch-up days cannot be smaller than the look-back days.");
        }

        if (e.getModalityFilter() != null && !e.getModalityFilter().isBlank()
                && !MODALITY.matcher(e.getModalityFilter().trim()).matches()) {
            problems.add("The modality filter must be a DICOM modality code such as MR.");
        }

        return problems;
    }

    public static void validateOrThrow(DicomDiscoveryEndpointEntity endpoint) {
        List<String> problems = problems(endpoint);

        if (!problems.isEmpty()) {
            throw new IllegalArgumentException(String.join(" ", problems));
        }
    }

    static String urlProblem(String value) {
        URI uri;

        try {
            uri = URI.create(value);
        } catch (IllegalArgumentException ex) {
            return "The DICOMweb base URL is not a valid URL.";
        }

        String scheme = uri.getScheme();

        if (scheme == null || !(scheme.equalsIgnoreCase("http") || scheme.equalsIgnoreCase("https"))) {
            return "The DICOMweb base URL must start with http:// or https://.";
        }

        if (uri.getHost() == null || uri.getHost().isBlank()) {
            return "The DICOMweb base URL needs a host name.";
        }

        if (uri.getUserInfo() != null) {
            return "Do not put a user name or password in the URL; use a credential variable.";
        }

        if (uri.getQuery() != null || uri.getFragment() != null) {
            return "The DICOMweb base URL must not contain a query or fragment.";
        }

        if (isLinkLocal(uri.getHost())) {
            return "Link-local addresses (169.254.x.x) are not allowed.";
        }

        return null;
    }

    private static boolean isLinkLocal(String host) {
        // Only literal addresses are inspected: no DNS lookup happens while validating.
        if (!host.matches("^[0-9.]+$") && !host.contains(":")) {
            return false;
        }

        try {
            return InetAddress.getByName(host).isLinkLocalAddress();
        } catch (Exception ex) {
            return false;
        }
    }

    private static void range(List<String> problems, String label, int value, int min, int max) {
        if (value < min || value > max) {
            problems.add(label + " must be between " + min + " and " + max + ".");
        }
    }
}
