package com.bms.processing.service.notification;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.Map;

/**
 * Tells open browser sessions that something new arrived for a user, so the bell updates at once. It only carries the
 * fact that something changed, never content: the receiving screen reads its own notifications through the secured
 * services. Local to this application instance; with several instances the bell's polling fallback covers the gap.
 */
@Component
public class NotificationBroadcaster {

    private static final Logger log = LoggerFactory.getLogger(NotificationBroadcaster.class);

    private final Map<String, Set<Runnable>> listeners = new ConcurrentHashMap<>();

    /** Registers a callback for one user; returns the action that unregisters it (call it when the screen detaches). */
    public Runnable register(String userId, Runnable onChange) {
        listeners.computeIfAbsent(userId, key -> new CopyOnWriteArraySet<>()).add(onChange);

        return () -> {
            Set<Runnable> set = listeners.get(userId);

            if (set != null) {
                set.remove(onChange);

                if (set.isEmpty()) {
                    listeners.remove(userId, set);
                }
            }
        };
    }

    public void notifyUsers(Collection<String> userIds) {
        for (String userId : userIds) {
            Set<Runnable> set = listeners.get(userId);

            if (set == null) {
                continue;
            }

            for (Runnable listener : set) {
                try {
                    listener.run();
                } catch (RuntimeException ex) {
                    // a dead session must never affect the publisher or other sessions
                    log.debug("Notification listener failed: {}", ex.getClass().getSimpleName());
                    set.remove(listener);
                }
            }

            if (set.isEmpty()) {
                listeners.remove(userId, set);
            }
        }
    }

    int listenerCount() {
        return listeners.values().stream().mapToInt(Set::size).sum();
    }
}
