package com.mihir.expenses.api;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.Set;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * The API has no login, so its protection is "only the person at this machine, through this app, can call it":
 * <ul>
 *   <li>the server binds to 127.0.0.1 (application.yml);</li>
 *   <li>the {@code Host} header must be a loopback name — this defeats DNS-rebinding, where a hostile web page
 *       re-points its own domain at 127.0.0.1 and then talks to the API as if it were same-origin;</li>
 *   <li>a browser-supplied {@code Origin}, when present, must be loopback too — this defeats cross-site form posts
 *       and fetches from other sites;</li>
 *   <li>every {@code /api} call must carry {@link CurrentUser#HEADER}. A custom header cannot be sent cross-origin
 *       without a CORS preflight (which this app never answers), so a plain {@code <form>} or {@code <img>} can't forge it.
 *       It also removes the silent "no header means user 1" fallback that used to hide client bugs.</li>
 * </ul>
 * The checks are in {@link #violation} so they can be unit-tested without a servlet container.
 */
@Component
public class LocalOnlyFilter extends OncePerRequestFilter {
    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest req) {
        String p = req.getRequestURI();
        return !(p.equals("/api") || p.startsWith("/api/"));
    }

    @Override
    protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain) throws ServletException, IOException {
        Optional<String> bad = violation(req.getHeader("Host"), req.getHeader("Origin"), req.getHeader(CurrentUser.HEADER));
        if (bad.isPresent()) {
            res.setStatus(bad.get().startsWith("Missing") ? HttpServletResponse.SC_BAD_REQUEST : HttpServletResponse.SC_FORBIDDEN);
            res.setContentType("application/json");
            res.setCharacterEncoding(StandardCharsets.UTF_8.name());
            res.getWriter().write("{\"error\":\"" + bad.get() + "\"}");
            return;
        }
        chain.doFilter(req, res);
    }

    /** Why a call to {@code /api/**} must be refused, or empty when it may proceed. Messages are fixed strings (no echo of input). */
    static Optional<String> violation(String host, String origin, String userIdHeader) {
        if (!isLoopbackHost(hostName(host))) return Optional.of("Forbidden: this API only answers on localhost");
        if (origin != null && !isLoopbackOrigin(origin)) return Optional.of("Forbidden: cross-site request");
        if (userIdHeader == null || userIdHeader.isBlank()) return Optional.of("Missing " + CurrentUser.HEADER + " header");
        return Optional.empty();
    }

    /** Host header without its port: {@code localhost:5173} → {@code localhost}, {@code [::1]:8080} → {@code [::1]}. */
    static String hostName(String hostHeader) {
        if (hostHeader == null) return "";
        String h = hostHeader.trim().toLowerCase();
        if (h.startsWith("[")) {
            int end = h.indexOf(']');
            return end < 0 ? h : h.substring(0, end + 1);
        }
        int colon = h.indexOf(':');
        return colon < 0 ? h : h.substring(0, colon);
    }

    static boolean isLoopbackHost(String name) { return LOOPBACK.contains(name); }

    static boolean isLoopbackOrigin(String origin) {
        try {
            URI u = URI.create(origin.trim());
            String scheme = u.getScheme();
            if (scheme == null || !(scheme.equals("http") || scheme.equals("https"))) return false;
            String h = u.getHost();   // IPv6 hosts come back bracketed, e.g. "[::1]"
            return h != null && isLoopbackHost(h.toLowerCase());
        } catch (IllegalArgumentException e) {
            return false;   // "null", garbage
        }
    }
}
