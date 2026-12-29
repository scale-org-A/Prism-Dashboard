package com.bms.processing.service.health;

import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.health.HealthAggregator.Entry;
import com.bms.processing.service.health.HealthAggregator.Level;
import com.bms.processing.service.health.HealthAggregator.Node;
import org.junit.jupiter.api.Test;

import java.util.List;

import static com.bms.processing.model.HealthCriticality.CRITICAL;
import static com.bms.processing.model.HealthCriticality.IMPORTANT;
import static com.bms.processing.model.HealthCriticality.OPTIONAL;
import static com.bms.processing.model.HealthStatus.DEGRADED;
import static com.bms.processing.model.HealthStatus.DOWN;
import static com.bms.processing.model.HealthStatus.HEALTHY;
import static com.bms.processing.model.HealthStatus.UNKNOWN;
import static com.bms.processing.service.health.HealthFixtures.entry;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

/** How component states combine up the hierarchy, and what criticality changes. */
class HealthAggregatorTest {

    private static HealthStatus systemStatus(Entry... entries) {
        Node org = HealthAggregator.build("Org", List.of(entries));

        return org.children().get(0).children().get(0).status();
    }

    private static Entry e(String key, HealthCriticality c, HealthStatus s) {
        return entry(key, c, "Core", null, true, s);
    }

    // ------------------------------------------------------------ criticality at the component level

    @Test
    void everythingHealthyIsHealthy() {
        assertEquals(HEALTHY, systemStatus(e("a", CRITICAL, HEALTHY), e("b", IMPORTANT, HEALTHY), e("c", OPTIONAL, HEALTHY)));
    }

    @Test
    void aCriticalComponentThatIsDownMakesItsSystemDown() {
        assertEquals(DOWN, systemStatus(e("a", CRITICAL, DOWN), e("b", IMPORTANT, HEALTHY)));
    }

    @Test
    void anImportantOrOptionalComponentThatIsDownOnlyDegradesItsSystem() {
        assertEquals(DEGRADED, systemStatus(e("a", CRITICAL, HEALTHY), e("b", IMPORTANT, DOWN)));
        assertEquals(DEGRADED, systemStatus(e("a", CRITICAL, HEALTHY), e("b", OPTIONAL, DOWN)));
    }

    @Test
    void aDegradedComponentDegradesItsSystemWhateverItsCriticality() {
        for (HealthCriticality c : HealthCriticality.values()) {
            assertEquals(DEGRADED, systemStatus(e("a", CRITICAL, HEALTHY), e("b", c, DEGRADED)), c.name());
        }
    }

    // ------------------------------------------------------------ not knowing

    @Test
    void anUnknownCriticalOrImportantComponentMakesItsSystemUnknownNotHealthy() {
        assertEquals(UNKNOWN, systemStatus(e("a", CRITICAL, HEALTHY), e("b", CRITICAL, UNKNOWN)));
        assertEquals(UNKNOWN, systemStatus(e("a", CRITICAL, HEALTHY), e("b", IMPORTANT, UNKNOWN)));
    }

    @Test
    void anOptionalComponentThatIsUnknownIsIgnored() {
        assertEquals(HEALTHY, systemStatus(e("a", CRITICAL, HEALTHY), e("b", OPTIONAL, UNKNOWN)));
    }

    @Test
    void aSystemWhoseOnlyMonitoredComponentsAreOptionalAndUnknownIsUnknown() {
        assertEquals(UNKNOWN, systemStatus(e("a", OPTIONAL, UNKNOWN)));
    }

    @Test
    void aKnownProblemOutranksNotKnowing() {
        assertEquals(DEGRADED, systemStatus(e("a", CRITICAL, UNKNOWN), e("b", IMPORTANT, DEGRADED)));
        assertEquals(DOWN, systemStatus(e("a", CRITICAL, UNKNOWN), e("b", CRITICAL, DOWN)));
    }

    // ------------------------------------------------------------ unmonitored components

    @Test
    void anUnmonitoredComponentIsNotCountedAndDoesNotTaintItsSystem() {
        Node org = HealthAggregator.build("Org", List.of(
                entry("a", CRITICAL, "Core", null, true, HEALTHY),
                entry("b", CRITICAL, "Core", null, false, UNKNOWN)));
        Node system = org.children().get(0).children().get(0);

        assertEquals(HEALTHY, system.status());
        assertEquals(1, system.monitored());
        assertEquals(2, system.total());
    }

    @Test
    void aSystemWithNothingMonitoredIsUnknownNeverInferredHealthy() {
        Node org = HealthAggregator.build("Org", List.of(entry("a", CRITICAL, "Core", null, false, UNKNOWN)));

        assertEquals(UNKNOWN, org.status());
        assertEquals(0, org.monitored());
        assertEquals(UNKNOWN, org.children().get(0).children().get(0).status());
    }

    @Test
    void aSiteWithNothingMonitoredDoesNotTaintAnotherSitesGoodNews() {
        Node org = HealthAggregator.build("Org", List.of(
                entry("a", CRITICAL, "Archive", "Site A", false, UNKNOWN),
                entry("b", CRITICAL, "Archive", "Site B", true, HEALTHY)));

        assertEquals(HEALTHY, org.status());
        assertEquals(1, org.monitored());
        assertEquals(2, org.total());
    }

    @Test
    void noComponentsAtAllIsUnknown() {
        Node org = HealthAggregator.build("Org", List.of());

        assertEquals(UNKNOWN, org.status());
        assertEquals(0, org.total());
        assertEquals(List.of(), org.children());
    }

    // ------------------------------------------------------------ the hierarchy

    @Test
    void componentsAreGroupedBySystemThenSiteWithOrganizationWideForNoSite() {
        Node org = HealthAggregator.build("Org", List.of(
                entry("db", CRITICAL, "Core platform", null, true, HEALTHY),
                entry("jobs", IMPORTANT, "Scheduled jobs", "  ", true, HEALTHY),
                entry("arch1", IMPORTANT, "Imaging archives", "Site A", true, HEALTHY),
                entry("arch2", IMPORTANT, "Imaging archives", "Site B", true, DEGRADED)));

        assertEquals(Level.ORGANIZATION, org.level());
        assertEquals(List.of("Organization-wide", "Site A", "Site B"), org.children().stream().map(Node::name).toList());

        Node orgWide = org.children().get(0);
        assertEquals(Level.SITE, orgWide.level());
        assertEquals(List.of("Core platform", "Scheduled jobs"), orgWide.children().stream().map(Node::name).toList());
        assertEquals(Level.SYSTEM, orgWide.children().get(0).level());

        Node leaf = orgWide.children().get(0).children().get(0);
        assertEquals(Level.COMPONENT, leaf.level());
        assertNotNull(leaf.entry());
        assertNull(org.entry());
    }

    @Test
    void aProblemInOneSiteReachesTheOrganizationButNotTheOtherSite() {
        Node org = HealthAggregator.build("Org", List.of(
                entry("a", CRITICAL, "Archive", "Site A", true, HEALTHY),
                entry("b", CRITICAL, "Archive", "Site B", true, DOWN)));

        assertEquals(HEALTHY, org.children().get(0).status());
        assertEquals(DOWN, org.children().get(1).status());
        assertEquals(DOWN, org.status());
        assertEquals(2, org.total());
    }

    @Test
    void theOrderIsSiteThenSystemThenNameSoThePageDoesNotJump() {
        Node first = HealthAggregator.build("Org", List.of(
                entry("z", CRITICAL, "B system", null, true, HEALTHY), entry("a", CRITICAL, "A system", null, true, HEALTHY)));
        Node second = HealthAggregator.build("Org", List.of(
                entry("a", CRITICAL, "A system", null, true, HEALTHY), entry("z", CRITICAL, "B system", null, true, HEALTHY)));

        assertEquals(first.children().get(0).children().stream().map(Node::name).toList(),
                second.children().get(0).children().stream().map(Node::name).toList());
    }

    // ------------------------------------------------------------ the matrix and the status order

    @Test
    void theContributionMatrixIsAsDocumented() {
        assertEquals(HEALTHY, HealthAggregator.contribution(HEALTHY, OPTIONAL));
        assertNull(HealthAggregator.contribution(UNKNOWN, OPTIONAL));
        assertEquals(UNKNOWN, HealthAggregator.contribution(UNKNOWN, IMPORTANT));
        assertEquals(DEGRADED, HealthAggregator.contribution(DEGRADED, OPTIONAL));
        assertEquals(DOWN, HealthAggregator.contribution(DOWN, CRITICAL));
        assertEquals(DEGRADED, HealthAggregator.contribution(DOWN, IMPORTANT));
        assertEquals(DEGRADED, HealthAggregator.contribution(DOWN, OPTIONAL));
    }

    @Test
    void worstOrdersDownDegradedUnknownHealthy() {
        assertEquals(DOWN, HealthStatus.worst(DEGRADED, DOWN));
        assertEquals(DEGRADED, HealthStatus.worst(UNKNOWN, DEGRADED));
        assertEquals(UNKNOWN, HealthStatus.worst(HEALTHY, UNKNOWN));
        assertEquals(HEALTHY, HealthStatus.worst(HEALTHY, HEALTHY));
        assertEquals(DOWN, HealthStatus.worst(DOWN, HEALTHY));
    }
}
