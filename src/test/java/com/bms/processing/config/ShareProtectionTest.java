package com.bms.processing.config;

import com.bms.processing.support.MutableClock;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.time.Duration;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ShareProtectionTest {

    private final MutableClock clock = new MutableClock(Instant.parse("2026-10-01T12:00:00Z"));

    @Test
    void limiterAllowsUpToTheLimitThenBlocksUntilTheWindowPasses() {
        var limiter = new FixedWindowRateLimiter();
        Duration window = Duration.ofMinutes(1);

        for (int i = 0; i < 3; i++) {
            assertTrue(limiter.tryAcquire("k", 3, window, clock.instant()));
        }
        assertFalse(limiter.tryAcquire("k", 3, window, clock.instant()));
        assertTrue(limiter.tryAcquire("other", 3, window, clock.instant()), "keys are independent");

        clock.advance(window);
        assertTrue(limiter.tryAcquire("k", 3, window, clock.instant()));
    }

    @Test
    void filterIgnoresNonSharePaths() throws Exception {
        var filter = new ShareProtectionFilter(clock, 1, 1, 1);
        var request = request("GET", "/upcoming", "10.0.0.1");
        var response = new MockHttpServletResponse();

        filter.doFilter(request, response, new MockFilterChain());
        filter.doFilter(request, response, new MockFilterChain());

        assertEquals(200, response.getStatus());
        assertNull(response.getHeader("Content-Security-Policy"));
    }

    @Test
    void pagesGetStrictSecurityHeaders() throws Exception {
        var filter = new ShareProtectionFilter(clock, 60, 10, 20);
        var response = new MockHttpServletResponse();

        filter.doFilter(request("GET", "/share/abc", "10.0.0.1"), response, new MockFilterChain());

        assertTrue(response.getHeader("Content-Security-Policy").contains("default-src 'none'"));
        assertEquals("no-referrer", response.getHeader("Referrer-Policy"));
        assertEquals("nosniff", response.getHeader("X-Content-Type-Options"));
        assertEquals("DENY", response.getHeader("X-Frame-Options"));
        assertEquals("no-store", response.getHeader("Cache-Control"));
    }

    @Test
    void fileResponsesKeepViewersWorkingButStayUnframeable() throws Exception {
        var filter = new ShareProtectionFilter(clock, 60, 10, 20);
        var response = new MockHttpServletResponse();

        filter.doFilter(request("GET", "/share/abc/files/1/view", "10.0.0.1"), response, new MockFilterChain());

        String csp = response.getHeader("Content-Security-Policy");
        assertNotNull(csp);
        assertTrue(csp.contains("frame-ancestors 'none'"));
        assertFalse(csp.contains("default-src 'none'"), "a restrictive default-src would break the PDF viewer");
    }

    @Test
    void sensitivePostsAreLimitedPerClientAddress() throws Exception {
        var filter = new ShareProtectionFilter(clock, 100, 3, 100);

        for (int i = 0; i < 3; i++) {
            var response = new MockHttpServletResponse();
            filter.doFilter(request("POST", "/share/tok/verify", "10.0.0.1"), response, new MockFilterChain());
            assertEquals(200, response.getStatus());
        }

        var blocked = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/share/tok/verify", "10.0.0.1"), blocked, new MockFilterChain());
        assertEquals(429, blocked.getStatus());
        assertEquals("60", blocked.getHeader("Retry-After"));

        var otherClient = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/share/tok/verify", "10.0.0.2"), otherClient, new MockFilterChain());
        assertEquals(200, otherClient.getStatus());
    }

    @Test
    void sensitivePostsAreAlsoLimitedPerLinkAcrossManyClients() throws Exception {
        var filter = new ShareProtectionFilter(clock, 100, 100, 2);

        for (int i = 1; i <= 2; i++) {
            var response = new MockHttpServletResponse();
            filter.doFilter(request("POST", "/share/tok/verify", "10.0.0." + i), response, new MockFilterChain());
            assertEquals(200, response.getStatus());
        }

        var distributed = new MockHttpServletResponse();
        filter.doFilter(request("POST", "/share/tok/verify", "10.0.0.99"), distributed, new MockFilterChain());
        assertEquals(429, distributed.getStatus(), "a new address must not reset the per-link budget");
    }

    private MockHttpServletRequest request(String method, String uri, String remoteAddr) {
        var request = new MockHttpServletRequest(method, uri);
        request.setRemoteAddr(remoteAddr);
        return request;
    }
}
