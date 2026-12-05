package com.mailapp.config;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.servlet.HandlerMapping;

import java.io.IOException;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Correlates API timing and mail-provider failures without logging request URLs,
 * parameters, payloads, addresses, credentials or response contents.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 20)
public final class ApiRequestDiagnosticsFilter extends OncePerRequestFilter {
    private static final Logger log = LoggerFactory.getLogger(ApiRequestDiagnosticsFilter.class);
    public static final String REQUEST_ID_HEADER = "X-Request-ID";
    private static final String CORRELATION = "correlationId";
    private static final Pattern CF_RAY = Pattern.compile("[0-9a-fA-F]{16,32}-[A-Za-z]{3}");
    private static final Set<String> HTTP_METHODS = Set.of("GET", "POST", "PUT", "PATCH", "DELETE", "HEAD", "OPTIONS");

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        String prefix = request.getContextPath() + "/api/";
        return !path.startsWith(prefix);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                    FilterChain chain) throws ServletException, IOException {
        // Do not trust a client-supplied request ID, or a stale ID on a reused thread.
        String id = UUID.randomUUID().toString();
        String ray = request.getHeader("CF-Ray");
        if (ray == null || !CF_RAY.matcher(ray).matches()) ray = "-";
        String method = HTTP_METHODS.contains(request.getMethod()) ? request.getMethod() : "OTHER";
        long started = System.nanoTime();
        boolean failed = true;
        MDC.put(CORRELATION, id);
        response.setHeader(REQUEST_ID_HEADER, id);
        try {
            chain.doFilter(request, response);
            failed = false;
        } finally {
            try {
                long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
                String route = safeRoute(request);
                int status = response.getStatus();
                // Do not generate one INFO log every 15 seconds for healthy polling.
                // Mail requests and errors are the important incident evidence.
                if (route.startsWith("mail.") || failed || status >= 400 || elapsedMs >= 1000) {
                    log.info("api_request id={} cf_ray={} route={} method={} status={} elapsed_ms={} outcome={}",
                            id, ray, route, method, status, elapsedMs,
                            failed ? "exception" : request.isAsyncStarted() ? "async_started" : "completed");
                }
            } finally {
                MDC.remove(CORRELATION);
            }
        }
    }

    /** Fixed labels only. Never log an actual URI, a folder name or a UID. */
    private static String safeRoute(HttpServletRequest request) {
        Object pattern = request.getAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE);
        if (pattern != null) {
            return switch (pattern.toString()) {
                case "/api/mails" -> "mail.list";
                case "/api/mails/folders" -> "mail.folders";
                case "/api/mails/{gmailId}/{folder}/{uid}" -> "mail.message";
                case "/api/mails/{gmailId}/{folder}/{uid}/attachments/{index}/download" -> "mail.attachment";
                case "/api/mails/{gmailId}/{folder}/{uid}/flags" -> "mail.flags";
                case "/api/mails/send" -> "mail.send";
                case "/api/public/config" -> "public.config";
                case "/api/gmail-accounts" -> "gmail.accounts";
                case "/api/auth/me" -> "auth.me";
                default -> "api.other";
            };
        }
        // Security filters can reject a request before Spring resolves a route.
        String path = request.getRequestURI();
        String base = request.getContextPath() + "/api/mails";
        if (path.equals(base)) return "mail.list";
        if (path.equals(base + "/folders")) return "mail.folders";
        if (path.startsWith(base + "/")) return "mail.other";
        return "api.unmapped";
    }
}
