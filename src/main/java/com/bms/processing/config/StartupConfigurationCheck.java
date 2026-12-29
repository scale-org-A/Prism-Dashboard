package com.bms.processing.config;

import jakarta.annotation.PostConstruct;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * Refuses to start when required secrets are missing and warns about unsafe production settings.
 * Messages name settings, never values.
 */
@Component
public class StartupConfigurationCheck {

    private static final Logger log = LoggerFactory.getLogger(StartupConfigurationCheck.class);

    private final Environment environment;

    public StartupConfigurationCheck(Environment environment) {
        this.environment = environment;
    }

    @PostConstruct
    void verify() {
        List<String> missing = missingRequiredSettings(environment);

        if (!missing.isEmpty()) {
            throw new IllegalStateException(
                    "Prism Dashboard cannot start: required secret settings are empty: "
                            + String.join(", ", missing)
                            + ". Provide them through environment variables or application-local.properties "
                            + "(see docs/DEPLOYMENT_SECURITY_CHECKLIST.md)."
            );
        }

        boolean production = environment.acceptsProfiles(Profiles.of("production"));

        for (String warning : warnings(environment, production)) {
            log.warn(warning);
        }
    }

    static List<String> missingRequiredSettings(Environment env) {
        List<String> missing = new ArrayList<>();

        if (isBlank(env.getProperty("spring.datasource.password"))) {
            missing.add("spring.datasource.password (PRISM_DB_PASSWORD)");
        }

        if (isBlank(env.getProperty("spring.security.oauth2.client.registration.keycloak.client-secret"))) {
            missing.add("spring.security.oauth2.client.registration.keycloak.client-secret (KEYCLOAK_CLIENT_SECRET)");
        }

        return missing;
    }

    static List<String> warnings(Environment env, boolean production) {
        List<String> warnings = new ArrayList<>();

        if (isBlank(env.getProperty("spring.mail.password"))) {
            warnings.add("spring.mail.password (MAIL_PASSWORD) is empty: notification and secure-share emails will fail.");
        }

        if (isBlank(env.getProperty("prism.keycloak.admin.client-secret"))) {
            warnings.add("prism.keycloak.admin.client-secret is empty: Manage > Users is disabled.");
        }

        if (production) {
            String externalUrl = env.getProperty("prism.external-base-url", "");

            if (!externalUrl.startsWith("https://")) {
                warnings.add("prism.external-base-url is not https: secure-share links and cookies are not protected in transit.");
            }

            if (!Boolean.parseBoolean(env.getProperty("server.servlet.session.cookie.secure", "false"))) {
                warnings.add("The session cookie is not marked Secure.");
            }

            if (isBlank(env.getProperty("prism.dicom.listener.accepted-calling-aets"))) {
                warnings.add("prism.dicom.listener.accepted-calling-aets is empty: the DICOM receiver accepts any calling AE title.");
            }
        }

        return warnings;
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}
