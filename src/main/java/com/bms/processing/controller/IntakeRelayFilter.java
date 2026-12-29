package com.bms.processing.controller;

import com.bms.processing.config.FixedWindowRateLimiter;
import com.bms.processing.service.intake.IntakeRelayAuth;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;

/**
 * 10202026 The door of the study-arrival relay ({@code /api/intake/**}): nothing gets past it without a configured bearer token, from an
 * allowed address, within the rate limits and the size limit. Machine to machine only: no session, no cookie, no CSRF token (the security
 * chain for this path is stateless; this filter is what authenticates). Failures answer with a fixed, short JSON body that says nothing about
 * why beyond the HTTP status class, and no request body is ever read before the caller is authenticated.
 */
@Component
public class IntakeRelayFilter extends OncePerRequestFilter {

    public static final String AUTHENTICATED = "prism.intake.authenticated";

    private static final String PREFIX = "/api/intake/";
    private static final Duration WINDOW = Duration.ofMinutes(1);

    private final IntakeRelayAuth auth;
    private final Clock clock;
    private final int requestsPerMinute;
    private final int failuresPerMinute;
    private final int maxBodyBytes;
    private final FixedWindowRateLimiter limiter = new FixedWindowRateLimiter();

    public IntakeRelayFilter(
            IntakeRelayAuth auth,
            Clock clock,
            @Value("${prism.intake.relay.requests-per-minute:600}") int requestsPerMinute,
            @Value("${prism.intake.relay.failed-auth-per-minute:20}") int failuresPerMinute,
            @Value("${prism.intake.relay.max-body-bytes:65536}") int maxBodyBytes
    ) {
        this.auth = auth;
        this.clock = clock;
        this.requestsPerMinute = requestsPerMinute;
        this.failuresPerMinute = failuresPerMinute;
        this.maxBodyBytes = maxBodyBytes;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        return !request.getRequestURI().substring(request.getContextPath().length()).startsWith(PREFIX);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain) throws ServletException, IOException {
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("X-Content-Type-Options", "nosniff");

        String client = request.getRemoteAddr();
        var now = clock.instant();

        if (!auth.addressAllowed(client)) {
            reject(response, 403, "forbidden");

            return;
        }

        if (!limiter.tryAcquire("all:" + client, requestsPerMinute, WINDOW, now)) {
            response.setHeader("Retry-After", "60");
            reject(response, 429, "rate limit");

            return;
        }

        if (!auth.configured()) {
            reject(response, 503, "relay credentials are not configured");

            return;
        }

        String header = request.getHeader("Authorization");
        String token = header != null && header.regionMatches(true, 0, "Bearer ", 0, 7) ? header.substring(7) : null;

        if (!auth.accepts(token)) {
            boolean more = limiter.tryAcquire("fail:" + client, failuresPerMinute, WINDOW, now);

            response.setHeader("WWW-Authenticate", "Bearer");
            reject(response, more ? 401 : 429, more ? "unauthorized" : "rate limit");

            return;
        }

        if (request.getContentLengthLong() > maxBodyBytes) {
            reject(response, 413, "too large");

            return;
        }

        request.setAttribute(AUTHENTICATED, Boolean.TRUE);
        chain.doFilter(request, response);
    }

    private static void reject(HttpServletResponse response, int status, String error) throws IOException {
        response.setStatus(status);
        response.setContentType("application/json");
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        response.getWriter().write("{\"error\":\"" + error + "\"}");
    }
}
