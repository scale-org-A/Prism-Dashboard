package com.bms.processing.service.notification;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.entity.NotificationRouteEntity;
import com.bms.processing.model.RouteTargetType;
import com.bms.processing.service.notification.DefaultRoutes.Target;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Turns a request, the configured routes and the known users into the set of people to notify. Pure.
 *
 * Rules: explicit recipients always count; configured routes replace the defaults for their category; a route only
 * applies at or above its minimum severity and, if it names a site, only for that site; only active, known users
 * can receive anything; the person who caused the event is never told about their own action.
 */
public final class RecipientResolver {

    private RecipientResolver() {
    }

    public static Set<String> resolve(
            NotificationRequest request,
            List<NotificationRouteEntity> configuredRoutes,
            List<AppUserEntity> users
    ) {
        Set<String> wanted = new LinkedHashSet<>(request.explicitRecipients());
        List<Target> targets = new ArrayList<>();

        if (configuredRoutes.isEmpty()) {
            targets.addAll(DefaultRoutes.forCategory(request.category()));
        } else {
            for (NotificationRouteEntity route : configuredRoutes) {
                if (!route.isEnabled() || !request.severity().atLeast(route.getMinSeverity())) {
                    continue;
                }

                if (route.getSiteName() != null && !route.getSiteName().isBlank()
                        && (request.siteName() == null || !route.getSiteName().trim().equalsIgnoreCase(request.siteName().trim()))) {
                    continue;
                }

                targets.add(new Target(route.getTargetType(), route.getTargetValue()));
            }
        }

        for (Target target : targets) {
            addTarget(wanted, target.type(), target.value(), request, users);
        }

        Set<String> known = new LinkedHashSet<>();

        for (AppUserEntity u : users) {
            if (u.isActive()) {
                known.add(u.getSubject());
            }
        }

        wanted.retainAll(known);

        if (request.actorUserId() != null) {
            wanted.remove(request.actorUserId());
        }

        return wanted;
    }

    /** Shared by escalation rules, which address people the same way. */
    public static void addTarget(Set<String> into, RouteTargetType type, String value, NotificationRequest request, List<AppUserEntity> users) {
        String v = value == null ? "" : value.trim().toUpperCase(Locale.ROOT);

        switch (type) {
            case ROLE -> users.stream().filter(u -> u.hasRole(v)).forEach(u -> into.add(u.getSubject()));
            case GROUP -> users.stream().filter(u -> u.inGroup(v)).forEach(u -> into.add(u.getSubject()));
            case USER -> users.stream().filter(u -> u.getSubject().equals(value == null ? "" : value.trim())).forEach(u -> into.add(u.getSubject()));
            case CASE_OWNER -> {
                if (request.caseOwnerUserId() != null) {
                    into.add(request.caseOwnerUserId());
                }
            }
            case TASK_ASSIGNEE -> {
                if (request.taskAssigneeUserId() != null) {
                    into.add(request.taskAssigneeUserId());
                }
            }
        }
    }
}
