package com.bms.processing.service;

import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.function.Supplier;

/**
 * Lets an in-process background job call the secured read services (for example the SLA dashboard) without a signed-in
 * user. The identity is named SYSTEM, so audit entries show it and not a person, and the context is restored afterwards.
 *
 * Only code inside this application can do this; there is no way to reach it from a request. Use it for read-only
 * evaluation, never to perform a change on behalf of nobody.
 */
public final class SystemSecurity {

    private SystemSecurity() {
    }

    public static <T> T run(Supplier<T> action) {
        SecurityContext original = SecurityContextHolder.getContext();
        SecurityContext system = SecurityContextHolder.createEmptyContext();

        system.setAuthentication(new UsernamePasswordAuthenticationToken("SYSTEM", null,
                List.of(new SimpleGrantedAuthority("ROLE_ADMIN"), new SimpleGrantedAuthority("ROLE_USER"))));

        SecurityContextHolder.setContext(system);

        try {
            return action.get();
        } finally {
            SecurityContextHolder.setContext(original);
        }
    }
}
