package com.bms.processing.service.health;

import com.bms.processing.entity.DicomConfigEntity;
import com.bms.processing.entity.DicomDiscoveryEndpointEntity;
import com.bms.processing.entity.HealthCheckResultEntity;
import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthKind;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.repository.DicomConfigRepository;
import com.bms.processing.repository.DicomDiscoveryEndpointRepository;
import com.bms.processing.repository.HealthCheckResultRepository;
import com.bms.processing.repository.HealthComponentRepository;
import com.bms.processing.service.JobRunRecorder;
import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;

import static com.bms.processing.service.health.HealthFixtures.T0;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Which components exist, what they start as, and what a sync never overwrites. */
@DataJpaTest(properties = "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({HealthComponentRegistry.class, JobRunRecorder.class, HealthComponentRegistryTest.Config.class})
class HealthComponentRegistryTest {

    @TestConfiguration
    static class Config {
        @Bean
        MutableClock clock() {
            return new MutableClock(T0);
        }
    }

    @Autowired HealthComponentRegistry registry;
    @Autowired HealthComponentRepository components;
    @Autowired HealthCheckResultRepository results;
    @Autowired DicomDiscoveryEndpointRepository endpoints;
    @Autowired DicomConfigRepository dicomConfigs;
    @Autowired JobRunRecorder recorder;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void setUp() {
        recorder.expect("email-outbox", Duration.ofSeconds(30));
        recorder.expect("sla-notifications", Duration.ofMinutes(10));
    }

    @AfterEach
    void tearDown() {
        jdbc.update("delete from health_check_result");
        jdbc.update("delete from health_component");
        jdbc.update("delete from dicom_discovery_endpoint");
        jdbc.update("delete from dicom_config");
    }

    private HealthComponentEntity get(String key) {
        return components.findByComponentKey(key).orElseThrow(() -> new AssertionError("no component " + key));
    }

    private DicomDiscoveryEndpointEntity endpoint(String name, String site) {
        DicomDiscoveryEndpointEntity e = new DicomDiscoveryEndpointEntity();
        e.setName(name);
        e.setSiteName(site);
        e.setCreatedAt(Instant.now());

        return endpoints.save(e);
    }

    private HealthCheckResultEntity result(Long componentId) {
        HealthCheckResultEntity r = new HealthCheckResultEntity();
        r.setComponentId(componentId);
        r.setCheckedAt(T0);
        r.setStatus(HealthStatus.HEALTHY);

        return results.save(r);
    }

    @Test
    void theBuiltInComponentsExistAndOnlyTheOnesThatContactNothingAreMonitoredFromTheStart() {
        registry.sync();

        for (String key : new String[] {"database", "application", "storage", "outbox"}) {
            assertTrue(get(key).isEnabled(), key);
            assertFalse(get(key).getKind().isExternal(), key);
        }

        for (String key : new String[] {"keycloak", "smtp"}) {
            assertFalse(get(key).isEnabled(), key + " contacts another system and starts off");
            assertTrue(get(key).getKind().isExternal(), key);
        }

        assertEquals(HealthCriticality.CRITICAL, get("database").getCriticality());
        assertEquals("Core platform", get("database").getSystemName());
        assertNull(get("database").getSiteName());
    }

    @Test
    void everyArchiveAndEveryDicomPeerGetsAComponentThatStartsOff() {
        DicomDiscoveryEndpointEntity archive = endpoint("Main archive", " Site A ");
        DicomConfigEntity peer = new DicomConfigEntity();
        peer.setConfigName("PACS one");
        peer = dicomConfigs.save(peer);

        registry.sync();

        HealthComponentEntity a = get("endpoint:" + archive.getId());
        assertEquals("Archive: Main archive", a.getDisplayName());
        assertEquals("Site A", a.getSiteName());
        assertEquals(HealthKind.DISCOVERY_ENDPOINT, a.getKind());
        assertFalse(a.isEnabled(), "nothing external is contacted until a system administrator says so");

        HealthComponentEntity p = get("echo:" + peer.getId());
        assertEquals("DICOM: PACS one", p.getDisplayName());
        assertFalse(p.isEnabled());
    }

    @Test
    void everyRegisteredJobGetsAMonitoredComponentWithASensibleInterval() {
        registry.sync();

        HealthComponentEntity fast = get("job:email-outbox");
        HealthComponentEntity slow = get("job:sla-notifications");

        assertTrue(fast.isEnabled());
        assertEquals(60, fast.getIntervalSeconds(), "a 30 s job is still checked at most once a minute");
        assertEquals(600, slow.getIntervalSeconds());
        assertEquals("Scheduled jobs", fast.getSystemName());
    }

    @Test
    void aSecondSyncAddsNothingAndNeverOverwritesWhatAnAdministratorSet() {
        registry.sync();
        long count = components.count();

        HealthComponentEntity db = get("database");
        db.setCriticality(HealthCriticality.OPTIONAL);
        db.setIntervalSeconds(900);
        db.setSystemName("My system");
        db.setSiteName("Site Z");
        db.setEnabled(false);
        components.save(db);

        registry.sync();

        assertEquals(count, components.count());
        HealthComponentEntity after = get("database");
        assertEquals(HealthCriticality.OPTIONAL, after.getCriticality());
        assertEquals(900, after.getIntervalSeconds());
        assertEquals("My system", after.getSystemName());
        assertEquals("Site Z", after.getSiteName());
        assertFalse(after.isEnabled());
    }

    @Test
    void aRenamedArchiveKeepsItsComponentAndItsSettingsButShowsTheNewName() {
        DicomDiscoveryEndpointEntity archive = endpoint("Old name", null);
        registry.sync();
        HealthComponentEntity c = get("endpoint:" + archive.getId());
        c.setEnabled(true);
        components.save(c);

        archive.setName("New name");
        endpoints.save(archive);
        registry.sync();

        HealthComponentEntity after = get("endpoint:" + archive.getId());
        assertEquals("Archive: New name", after.getDisplayName());
        assertTrue(after.isEnabled());
        assertEquals(c.getId(), after.getId());
    }

    @Test
    void aDeletedArchiveTakesItsComponentAndHistoryWithItAndNobodyElsesHistory() {
        DicomDiscoveryEndpointEntity gone = endpoint("Doomed", null);
        DicomDiscoveryEndpointEntity kept = endpoint("Kept", null);
        registry.sync();
        Long goneId = get("endpoint:" + gone.getId()).getId();
        Long keptId = get("endpoint:" + kept.getId()).getId();
        Long dbId = get("database").getId();
        result(goneId);
        result(goneId);
        result(keptId);
        result(dbId);

        endpoints.deleteById(gone.getId());
        registry.sync();

        assertTrue(components.findByComponentKey("endpoint:" + gone.getId()).isEmpty());
        assertEquals(0, results.countByComponentId(goneId));
        assertEquals(1, results.countByComponentId(keptId), "another component's history is untouched");
        assertEquals(1, results.countByComponentId(dbId));
    }
}
