package com.mailapp.exception;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import jakarta.mail.MessagingException;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.HandlerMapping;

import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.sql.SQLException;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class GlobalExceptionHandlerTest {
    private ErrorResponse conflict(String name, String path) {
        var request = new MockHttpServletRequest("POST", path);
        var sql = new SQLException("fixture rejected value must not leak", "23000", 1062);
        var cause = new ConstraintViolationException("fixture duplicate", sql, name);
        var response = new GlobalExceptionHandler().handleDataConflict(
                new DataIntegrityViolationException("fixture conflict", cause), request);
        assertEquals(409, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertFalse(response.getBody().message().contains("fixture rejected value"));
        return response.getBody();
    }

    @Test
    void legacyAndNewUsernameConstraintsReturnSameContract() {
        for (String name : new String[]{"users.username", "`users`.`username`",
                "'users.username'", "username", "uk_users_username_ci", "mailapp_db.users.username"}) {
            assertEquals("USERNAME_TAKEN", conflict(name, "/api/auth/register").code());
        }
        assertEquals("USERNAME_TAKEN", conflict("username", "/api/admin/users").code());
    }

    @Test
    void accountRevisionConflictUsesSafe409() {
        var response = new GlobalExceptionHandler().handleAccountRevisionConflict(
                new org.springframework.dao.OptimisticLockingFailureException("internal fixture details"),
                new MockHttpServletRequest("PATCH", "/api/gmail-accounts/1"));
        assertEquals(409, response.getStatusCode().value());
        assertNotNull(response.getBody());
        assertEquals("GMAIL_ACCOUNT_CHANGED", response.getBody().code());
        assertFalse(response.getBody().message().contains("internal fixture details"));
    }

    @Test
    void emailAndUnknownConstraintsRemainDistinctWithoutRawSqlMessage() {
        assertEquals("EMAIL_TAKEN", conflict("users.uk_users_email", "/api/auth/register").code());
        assertEquals("EMAIL_TAKEN", conflict("users.email", "/api/admin/users").code());
        assertEquals("CONFLICT", conflict("other.username", "/api/auth/register").code());
        assertEquals("CONFLICT", conflict("username", "/api/gmail-accounts").code());
        assertEquals("CONFLICT", conflict(null, "/api/auth/register").code());
    }

    @Test
    void wrappedTimeoutReturns504AndLogsOnlySafeDiagnostics() {
        var logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        String previousCorrelationId = MDC.get("correlationId");
        String correlationId = UUID.randomUUID().toString();
        try {
            MDC.put("correlationId", correlationId);
            var request = new MockHttpServletRequest("GET", "/api/mails/1/private@example.invalid/42");
            request.setQueryString("token=secret-query-value");
            request.addHeader("Authorization", "Bearer secret-header-value");
            request.setAttribute(HandlerMapping.BEST_MATCHING_PATTERN_ATTRIBUTE, "/api/mails/{gmailId}/{folder}/{uid}");
            var cause = new MessagingException("IMAP secret-provider-value",
                    new SocketTimeoutException("private@example.invalid"));
            var response = new GlobalExceptionHandler().handleMailConnectionException(
                    new MailNetworkException("Không thể đọc nội dung thư.", cause), request);

            assertEquals(504, response.getStatusCode().value());
            assertEquals(MediaType.APPLICATION_JSON, response.getHeaders().getContentType());
            assertNotNull(response.getBody());
            assertEquals(504, response.getBody().status());
            assertEquals("Gateway Timeout", response.getBody().error());
            assertEquals("GMAIL_CONNECTION_ERROR", response.getBody().code());
            assertEquals(response.getBody().code(), response.getBody().errorCode());
            assertEquals("Không thể đọc nội dung thư.", response.getBody().message());
            assertEquals(request.getRequestURI(), response.getBody().path());

            assertEquals(1, captured.list.size());
            var event = captured.list.getFirst();
            String log = event.getFormattedMessage();
            assertTrue(log.contains("status=504"));
            assertTrue(log.contains("code=GMAIL_CONNECTION_ERROR"));
            assertTrue(log.contains("route=/api/mails/{gmailId}/{folder}/{uid}"));
            assertTrue(log.contains("correlationId=" + correlationId));
            assertTrue(log.contains("rootException=java.net.SocketTimeoutException"));
            assertTrue(log.contains("causeChain=[com.mailapp.exception.MailNetworkException, jakarta.mail.MessagingException, java.net.SocketTimeoutException]"));
            assertTrue(log.contains("causeChainComplete=true"));
            assertFalse(log.contains("private@example.invalid"));
            assertFalse(log.contains("secret-"));
            assertFalse(log.contains("Không thể đọc nội dung thư."));
            assertNull(event.getThrowableProxy());
        } finally {
            if (previousCorrelationId == null) MDC.remove("correlationId");
            else MDC.put("correlationId", previousCorrelationId);
            logger.detachAppender(captured);
            captured.stop();
        }
    }

    @Test
    void networkAndAuthFailuresPreserveStatusWithoutGuessingTimeoutFromMessage() {
        var handler = new GlobalExceptionHandler();
        var request = new MockHttpServletRequest("GET", "/api/mails");
        var unavailable = handler.handleMailConnectionException(
                new MailNetworkException("Safe network error", new ConnectException("timeout mentioned in raw message")), request);
        assertEquals(502, unavailable.getStatusCode().value());
        assertNotNull(unavailable.getBody());
        assertEquals(502, unavailable.getBody().status());
        assertEquals("Bad Gateway", unavailable.getBody().error());
        assertEquals("Safe network error", unavailable.getBody().message());

        var rejected = handler.handleMailConnectionException(
                new MailAuthException("Safe auth error", new SocketTimeoutException("raw details")), request);
        assertEquals(422, rejected.getStatusCode().value());
        assertNotNull(rejected.getBody());
        assertEquals("GMAIL_AUTH_FAILED", rejected.getBody().code());

        var timeout = handler.handleMailConnectionException(new MailNetworkException("Safe timeout", true), request);
        assertEquals(504, timeout.getStatusCode().value());
    }

    @Test
    void missingOrUnsafeCorrelationIdGetsFreshServerIdWithoutLoggingRawPath() {
        var logger = (Logger) LoggerFactory.getLogger(GlobalExceptionHandler.class);
        var captured = new ListAppender<ILoggingEvent>();
        captured.start();
        logger.addAppender(captured);
        String previousCorrelationId = MDC.get("correlationId");
        try {
            MDC.put("correlationId", "private@example.invalid");
            var request = new MockHttpServletRequest("GET", "/api/mails/private@example.invalid");
            request.addHeader("X-Request-ID", "secret-client-id");
            var handler = new GlobalExceptionHandler();
            var ex = new MailNetworkException("Safe error");
            handler.handleMailConnectionException(ex, request);
            handler.handleMailConnectionException(ex, request);
            assertEquals(2, captured.list.size());
            String firstId = captured.list.getFirst().getFormattedMessage().split("correlationId=")[1].split(" ")[0];
            String secondId = captured.list.getLast().getFormattedMessage().split("correlationId=")[1].split(" ")[0];
            assertEquals(firstId, UUID.fromString(firstId).toString());
            assertEquals(secondId, UUID.fromString(secondId).toString());
            assertNotEquals(firstId, secondId);
            for (var event : captured.list) {
                String log = event.getFormattedMessage();
                assertTrue(log.contains("route=unmapped"));
                assertFalse(log.contains("private@example.invalid"));
                assertFalse(log.contains("secret-client-id"));
                assertNull(event.getThrowableProxy());
            }
        } finally {
            if (previousCorrelationId == null) MDC.remove("correlationId");
            else MDC.put("correlationId", previousCorrelationId);
            logger.detachAppender(captured);
            captured.stop();
        }
    }
}
