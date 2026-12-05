package com.mailapp.config;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.web.servlet.HandlerMapping;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class ApiRequestDiagnosticsFilterTest {
    @Test
    void correlatesMailErrorsWithoutLoggingIdentifiersOrPrivateData() throws Exception {
        var filter = new ApiRequestDiagnosticsFilter();
        var request = new MockHttpServletRequest("GET", "/api/mails/938/private-label/9123");
        request.setQueryString("q=private-query");
        request.addHeader("Authorization", "Bearer secret-token");
        request.addHeader("X-Request-ID", "spoofed-id");
        request.addHeader("CF-Ray", "0123456789abcdef-HKG");
        var response = new MockHttpServletResponse();
        var logger = (Logger) LoggerFactory.getLogger(ApiRequestDiagnosticsFilter.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            MDC.put("correlationId", "old-id");
            filter.doFilter(request, response, (req, res) -> {
                String id = response.getHeader(ApiRequestDiagnosticsFilter.REQUEST_ID_HEADER);
                assertNotNull(id);
                assertDoesNotThrow(() -> UUID.fromString(id));
                assertEquals(id, MDC.get("correlationId"));
                req.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/mails/{gmailId}/{folder}/{uid}");
                response.setStatus(502);
            });
            assertNull(MDC.get("correlationId"));
            assertEquals(1, appender.list.size());
            String log = appender.list.getFirst().getFormattedMessage();
            assertTrue(log.contains("id=" + response.getHeader(ApiRequestDiagnosticsFilter.REQUEST_ID_HEADER)));
            assertTrue(log.contains("cf_ray=0123456789abcdef-HKG"));
            assertTrue(log.contains("route=mail.message"));
            assertTrue(log.contains("status=502"));
            for (String secret : new String[]{"private-label", "private-query", "secret-token", "spoofed-id", "old-id", "/api/mails/938"}) {
                assertFalse(log.contains(secret), secret);
            }
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            MDC.remove("correlationId");
        }
    }

    @Test
    void rejectedRayAndExceptionStillClearCorrelation() {
        var request = new MockHttpServletRequest("GET", "/api/mails");
        request.addHeader("CF-Ray", "invalid secret");
        var response = new MockHttpServletResponse();
        var filter = new ApiRequestDiagnosticsFilter();
        var logger = (Logger) LoggerFactory.getLogger(ApiRequestDiagnosticsFilter.class);
        var appender = new ListAppender<ILoggingEvent>();
        appender.start();
        logger.addAppender(appender);
        try {
            assertThrows(ServletException.class, () -> filter.doFilter(request, response,
                    (req, res) -> { throw new ServletException("secret exception message"); }));
            assertNull(MDC.get("correlationId"));
            String log = appender.list.getFirst().getFormattedMessage();
            assertTrue(log.contains("cf_ray=-"));
            assertTrue(log.contains("outcome=exception"));
            assertFalse(log.contains("invalid secret"));
            assertFalse(log.contains("secret exception message"));
        } finally {
            logger.detachAppender(appender);
            appender.stop();
            MDC.remove("correlationId");
        }
    }
}
