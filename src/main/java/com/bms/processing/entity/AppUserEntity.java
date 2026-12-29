package com.bms.processing.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;

import java.time.Instant;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/**
 * A Keycloak user who has signed in to Prism. Keyed by the stable Keycloak subject.
 *
 * Gives the assignee picker, task ownership and notification routing a list of real users without needing the
 * Keycloak Admin API (which only administrators may call). It is a cache of what the identity provider said at the
 * last login; Keycloak remains the source of truth for roles, so these snapshots are used for addressing and
 * display, never for authorization decisions.
 */
@Entity
@Table(name = "app_user_directory", uniqueConstraints = @UniqueConstraint(name = "uk_app_user_directory_subject", columnNames = "subject"))
public class AppUserEntity {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(nullable = false, length = 100)
    private String subject;

    private String username;

    @Column(name = "display_name")
    private String displayName;

    @Column(length = 320)
    private String email;

    /** Comma separated, upper case, without the ROLE_ prefix, e.g. {@code ADMIN,USER}. */
    @Column(name = "role_names", columnDefinition = "TEXT")
    private String roleNames;

    /** Comma separated, upper case, without the GROUP_ prefix, e.g. {@code BMS}. */
    @Column(name = "group_names", columnDefinition = "TEXT")
    private String groupNames;

    @Column(name = "first_seen_at", nullable = false)
    private Instant firstSeenAt;

    @Column(name = "last_login_at", nullable = false)
    private Instant lastLoginAt;

    @Column(nullable = false)
    private boolean active = true;

    public AppUserEntity() {
    }

    public Set<String> roles() {
        return split(roleNames);
    }

    public Set<String> groups() {
        return split(groupNames);
    }

    public boolean hasRole(String role) {
        return role != null && roles().contains(role.toUpperCase(Locale.ROOT));
    }

    public boolean inGroup(String group) {
        return group != null && groups().contains(group.toUpperCase(Locale.ROOT));
    }

    /** Name for lists: display name, else login name, else the subject. */
    public String label() {
        if (displayName != null && !displayName.isBlank()) {
            return displayName;
        }

        if (username != null && !username.isBlank()) {
            return username;
        }

        return subject;
    }

    private static Set<String> split(String csv) {
        if (csv == null || csv.isBlank()) {
            return Set.of();
        }

        Set<String> values = new LinkedHashSet<>();

        Arrays.stream(csv.split(",")).map(String::trim).filter(value -> !value.isEmpty()).forEach(values::add);

        return values;
    }

    public Long getId() {
        return id;
    }

    public String getSubject() {
        return subject;
    }

    public void setSubject(String subject) {
        this.subject = subject;
    }

    public String getUsername() {
        return username;
    }

    public void setUsername(String username) {
        this.username = username;
    }

    public String getDisplayName() {
        return displayName;
    }

    public void setDisplayName(String displayName) {
        this.displayName = displayName;
    }

    public String getEmail() {
        return email;
    }

    public void setEmail(String email) {
        this.email = email;
    }

    public String getRoleNames() {
        return roleNames;
    }

    public void setRoleNames(String roleNames) {
        this.roleNames = roleNames;
    }

    public String getGroupNames() {
        return groupNames;
    }

    public void setGroupNames(String groupNames) {
        this.groupNames = groupNames;
    }

    public Instant getFirstSeenAt() {
        return firstSeenAt;
    }

    public void setFirstSeenAt(Instant firstSeenAt) {
        this.firstSeenAt = firstSeenAt;
    }

    public Instant getLastLoginAt() {
        return lastLoginAt;
    }

    public void setLastLoginAt(Instant lastLoginAt) {
        this.lastLoginAt = lastLoginAt;
    }

    public boolean isActive() {
        return active;
    }

    public void setActive(boolean active) {
        this.active = active;
    }
}
