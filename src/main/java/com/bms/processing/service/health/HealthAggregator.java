package com.bms.processing.service.health;

import com.bms.processing.entity.HealthComponentEntity;
import com.bms.processing.model.HealthCriticality;
import com.bms.processing.model.HealthStatus;
import com.bms.processing.service.health.HealthStateCalculator.Effective;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the hierarchy Organization, Site, System, Component and works out each level's status. Pure.
 *
 * <p>At the component level criticality decides how far a problem spreads: a CRITICAL component that is DOWN makes its
 * group DOWN; an IMPORTANT one (or an OPTIONAL one) only DEGRADED; an OPTIONAL component's UNKNOWN is ignored. Above that
 * a group is as bad as its worst monitored child. Components nobody monitors are not counted, and a group with none
 * monitored is UNKNOWN: nothing is ever inferred healthy from nothing.
 */
public final class HealthAggregator {

    public enum Level {
        ORGANIZATION, SITE, SYSTEM, COMPONENT
    }

    public record Entry(HealthComponentEntity component, Effective state) {
    }

    /**
     * @param monitored how many components below are actually monitored
     * @param total     how many components there are below
     * @param entry     set on COMPONENT nodes only
     */
    public record Node(Level level, String name, HealthStatus status, int monitored, int total, List<Node> children, Entry entry) {
    }

    static final String ORGANIZATION_WIDE = "Organization-wide";

    private HealthAggregator() {
    }

    public static Node build(String organizationName, List<Entry> entries) {
        Map<String, Map<String, List<Entry>>> bySite = new LinkedHashMap<>();

        entries.stream()
                .sorted(Comparator.comparing((Entry e) -> siteOf(e)).thenComparing(e -> e.component().getSystemName())
                        .thenComparing(e -> e.component().getDisplayName()))
                .forEach(e -> bySite.computeIfAbsent(siteOf(e), k -> new LinkedHashMap<>())
                        .computeIfAbsent(e.component().getSystemName(), k -> new ArrayList<>()).add(e));

        List<Node> sites = new ArrayList<>();

        for (Map.Entry<String, Map<String, List<Entry>>> site : bySite.entrySet()) {
            List<Node> systems = new ArrayList<>();

            for (Map.Entry<String, List<Entry>> system : site.getValue().entrySet()) {
                systems.add(systemNode(system.getKey(), system.getValue()));
            }

            sites.add(group(Level.SITE, site.getKey(), systems));
        }

        return group(Level.ORGANIZATION, organizationName, sites);
    }

    private static Node systemNode(String name, List<Entry> entries) {
        List<Node> leaves = entries.stream()
                .map(e -> new Node(Level.COMPONENT, e.component().getDisplayName(), e.state().status(),
                        e.state().monitored() ? 1 : 0, 1, List.of(), e))
                .toList();

        HealthStatus status = null;
        int monitored = 0;

        for (Entry e : entries) {
            if (!e.state().monitored()) {
                continue;
            }

            monitored++;
            HealthStatus contribution = contribution(e.state().status(), e.component().getCriticality());

            if (contribution != null) {
                status = status == null ? contribution : HealthStatus.worst(status, contribution);
            }
        }

        // only optional components were monitored and all of them are unknown: still nothing is known
        return new Node(Level.SYSTEM, name, monitored == 0 || status == null ? HealthStatus.UNKNOWN : status, monitored, entries.size(), leaves, null);
    }

    private static Node group(Level level, String name, List<Node> children) {
        HealthStatus status = null;
        int monitored = 0;
        int total = 0;

        for (Node child : children) {
            total += child.total();
            monitored += child.monitored();

            if (child.monitored() > 0) {
                status = status == null ? child.status() : HealthStatus.worst(status, child.status());
            }
        }

        return new Node(level, name, status == null ? HealthStatus.UNKNOWN : status, monitored, total, children, null);
    }

    /** What one component adds to its group, or null when it adds nothing. */
    static HealthStatus contribution(HealthStatus status, HealthCriticality criticality) {
        return switch (status) {
            case HEALTHY -> HealthStatus.HEALTHY;
            case UNKNOWN -> criticality == HealthCriticality.OPTIONAL ? null : HealthStatus.UNKNOWN;
            case DEGRADED -> HealthStatus.DEGRADED;
            case DOWN -> criticality == HealthCriticality.CRITICAL ? HealthStatus.DOWN : HealthStatus.DEGRADED;
        };
    }

    private static String siteOf(Entry e) {
        String site = e.component().getSiteName();

        return site == null || site.isBlank() ? ORGANIZATION_WIDE : site.trim();
    }
}
