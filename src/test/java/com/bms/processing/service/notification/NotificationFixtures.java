package com.bms.processing.service.notification;

import com.bms.processing.entity.AppUserEntity;
import com.bms.processing.repository.AppUserRepository;

import java.time.Instant;

/** Synthetic users for the notification tests. */
final class NotificationFixtures {

    static final Instant T0 = Instant.parse("2026-10-01T12:00:00Z");

    private NotificationFixtures() {
    }

    static AppUserEntity user(AppUserRepository users, String subject, String roles, String groups, String email) {
        AppUserEntity u = new AppUserEntity();
        u.setSubject(subject);
        u.setUsername(subject);
        u.setDisplayName(subject.toUpperCase());
        u.setEmail(email);
        u.setRoleNames(roles);
        u.setGroupNames(groups);
        u.setFirstSeenAt(T0);
        u.setLastLoginAt(T0);

        return users.save(u);
    }
}
