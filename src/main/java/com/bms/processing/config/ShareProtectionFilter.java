package com.bms.processing.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.time.Clock;
import java.time.Duration;

/**
 * Hardening for the public {@code /share/**} endpoints: security response headers and rate limiting.
 *
 * Limits are per client address and, for the sensitive POST endpoints, also per share link, so a
 * distributed guesser cannot hammer one link from many addresses. Behind a reverse proxy configure
 * {@code server.forward-headers-strategy} so the real client address is seen here.
 */
@Component
public class ShareProtectionFilter extends OncePerRequestFilter {

    private static final Duration WINDOW = Duration.ofMinutes(1);

    // Pages: nothing external, no scripts. Inline style is used by the template.
    private static final String PAGE_CSP =
            "default-src 'none'; style-src 'unsafe-inline'; img-src 'self'; form-action 'self'; "
                    + "base-uri 'none'; frame-ancestors 'none'";

    // File responses must stay renderable by the browser's PDF/image viewers, so only framing is restricted.
    private static final String FILE_CSP = "frame-ancestors 'none'; base-uri 'none'";

    private final FixedWindowRateLimiter limiter = new FixedWindowRateLimiter();
    private final Clock clock;
    private final int requestsPerMinute;
    private final int sensitivePerMinute;
    private final int sensitivePerLinkPerMinute;

    public ShareProtectionFilter(
            Clock clock,
            @Value("${prism.share.rate-limit.requests-per-minute:60}") int requestsPerMinute,
            @Value("${prism.share.rate-limit.sensitive-per-minute:10}") int sensitivePerMinute,
            @Value("${prism.share.rate-limit.sensitive-per-link-per-minute:20}") int sensitivePerLinkPerMinute
    ) {
        this.clock = clock;
        this.requestsPerMinute = requestsPerMinute;
        this.sensitivePerMinute = sensitivePerMinute;
        this.sensitivePerLinkPerMinute = sensitivePerLinkPerMinute;
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        return !path.startsWith("/share/");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain chain
    ) throws ServletException, IOException {
        String path = request.getRequestURI().substring(request.getContextPath().length());
        boolean isFile = path.contains("/files/");

        response.setHeader("X-Content-Type-Options", "nosniff");
        response.setHeader("Referrer-Policy", "no-referrer");
        response.setHeader("X-Frame-Options", "DENY");
        response.setHeader("Permissions-Policy", "camera=(), microphone=(), geolocation=()");
        response.setHeader("Content-Security-Policy", isFile ? FILE_CSP : PAGE_CSP);
        response.setHeader("Cache-Control", "no-store");

        var now = clock.instant();
        String client = request.getRemoteAddr();

        boolean allowed = limiter.tryAcquire("all:" + client, requestsPerMinute, WINDOW, now);

        if (allowed && "POST".equalsIgnoreCase(request.getMethod())) {
            allowed = limiter.tryAcquire("post:" + client, sensitivePerMinute, WINDOW, now)
                    && limiter.tryAcquire("link:" + linkKey(path), sensitivePerLinkPerMinute, WINDOW, now);
        }

        if (!allowed) {
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(WINDOW.toSeconds()));
            response.setContentType("text/plain");
            response.getWriter().write("Too many requests. Please wait a minute and try again.");
            return;
        }

        chain.doFilter(request, response);
    }

    /** /share/{token}/... -> {token}; used only as an in-memory key and never logged. */
    private String linkKey(String path) {
        String rest = path.substring("/share/".length());
        int slash = rest.indexOf('/');
        return slash < 0 ? rest : rest.substring(0, slash);
    }
}
