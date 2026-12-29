package com.bms.processing.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupConfigurationCheckTest {

    private MockEnvironment fullyConfigured() {
        return new MockEnvironment()
                .withProperty("spring.datasource.password", "db-secret-value")
                .withProperty("spring.security.oauth2.client.registration.keycloak.client-secret", "kc-secret-value")
                .withProperty("spring.mail.password", "mail-secret-value")
                .withProperty("prism.keycloak.admin.client-secret", "admin-secret-value");
    }

    @Test
    void startsWhenRequiredSecretsArePresent() {
        new StartupConfigurationCheck(fullyConfigured()).verify();
    }

    @Test
    void refusesToStartWithoutTheDatabasePasswordOrTheKeycloakClientSecret() {
        var env = new MockEnvironment();

        var ex = assertThrows(IllegalStateException.class, () -> new StartupConfigurationCheck(env).verify());

        assertTrue(ex.getMessage().contains("PRISM_DB_PASSWORD"));
        assertTrue(ex.getMessage().contains("KEYCLOAK_CLIENT_SECRET"));
    }

    @Test
    void blankValuesCountAsMissing() {
        var env = fullyConfigured()
                .withProperty("spring.datasource.password", "   ")
                .withProperty("spring.security.oauth2.client.registration.keycloak.client-secret", "");

        assertEquals(2, StartupConfigurationCheck.missingRequiredSettings(env).size());
    }

    @Test
    void theFailureMessageNamesSettingsButNeverEchoesValues() {
        var env = fullyConfigured().withProperty("spring.datasource.password", "");

        var ex = assertThrows(IllegalStateException.class, () -> new StartupConfigurationCheck(env).verify());

        assertFalse(ex.getMessage().contains("kc-secret-value"));
        assertFalse(ex.getMessage().contains("mail-secret-value"));
        assertFalse(ex.getMessage().contains("admin-secret-value"));
    }

    @Test
    void optionalSettingsOnlyWarn() {
        var env = fullyConfigured()
                .withProperty("spring.mail.password", "")
                .withProperty("prism.keycloak.admin.client-secret", "");

        List<String> warnings = StartupConfigurationCheck.warnings(env, false);

        assertEquals(2, warnings.size());
        new StartupConfigurationCheck(env).verify();
    }

    @Test
    void productionWarnsAboutPlainHttpInsecureCookiesAndAnOpenDicomReceiver() {
        var env = fullyConfigured()
                .withProperty("prism.external-base-url", "http://prism.example.test")
                .withProperty("server.servlet.session.cookie.secure", "false");

        List<String> warnings = StartupConfigurationCheck.warnings(env, true);

        assertTrue(warnings.stream().anyMatch(w -> w.contains("not https")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("Secure")));
        assertTrue(warnings.stream().anyMatch(w -> w.contains("accepts any calling AE title")));

        var hardened = fullyConfigured()
                .withProperty("prism.external-base-url", "https://prism.example.test")
                .withProperty("server.servlet.session.cookie.secure", "true")
                .withProperty("prism.dicom.listener.accepted-calling-aets", "ARCHIVE");

        assertTrue(StartupConfigurationCheck.warnings(hardened, true).isEmpty());
    }
}
