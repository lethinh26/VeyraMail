package com.mailapp.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.mailapp.exception.ErrorResponse;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ReadListener;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletInputStream;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Giới hạn kích thước JSON payload cho các endpoint /api/auth/** (mặc định 64 KB)
 * nhằm chống tấn công DoS bằng body JSON phình to (kể cả khi gửi chunked không có Content-Length).
 * Trả về 413 PAYLOAD_TOO_LARGE theo định dạng ErrorResponse thống nhất.
 */
@Component
public class AuthPayloadLimitFilter extends OncePerRequestFilter {

    private final ObjectMapper objectMapper;
    private final long maxBytes;

    public AuthPayloadLimitFilter(
            ObjectMapper objectMapper,
            @Value("${mailapp.auth.max-payload-bytes:65536}") long maxBytes) {
        this.objectMapper = objectMapper;
        this.maxBytes = maxBytes;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        String path = request.getServletPath();
        if (path == null || path.isBlank()) {
            path = request.getRequestURI().substring(request.getContextPath().length());
        }
        String method = request.getMethod();
        boolean isAuthWrite = path.startsWith("/api/auth/")
                && ("POST".equalsIgnoreCase(method) || "PUT".equalsIgnoreCase(method) || "PATCH".equalsIgnoreCase(method));

        if (!isAuthWrite || maxBytes <= 0) {
            filterChain.doFilter(request, response);
            return;
        }

        long contentLength = request.getContentLengthLong();
        if (contentLength > maxBytes) {
            writePayloadTooLarge(request, response);
            return;
        }

        BoundedRequestWrapper wrapped = new BoundedRequestWrapper(request, maxBytes);
        try {
            filterChain.doFilter(wrapped, response);
        } catch (PayloadLimitExceededException ex) {
            if (!response.isCommitted()) {
                writePayloadTooLarge(request, response);
            }
        } catch (ServletException ex) {
            if (isLimitCause(ex) && !response.isCommitted()) {
                writePayloadTooLarge(request, response);
                return;
            }
            throw ex;
        }
    }

    private boolean isLimitCause(Throwable t) {
        Throwable cur = t;
        while (cur != null) {
            if (cur instanceof PayloadLimitExceededException) {
                return true;
            }
            cur = cur.getCause();
        }
        return false;
    }

    private void writePayloadTooLarge(HttpServletRequest request, HttpServletResponse response) throws IOException {
        response.setStatus(HttpStatus.PAYLOAD_TOO_LARGE.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.setCharacterEncoding(StandardCharsets.UTF_8.name());
        ErrorResponse body = ErrorResponse.of(
                HttpStatus.PAYLOAD_TOO_LARGE.value(),
                HttpStatus.PAYLOAD_TOO_LARGE.getReasonPhrase(),
                "Kích thước dữ liệu yêu cầu vượt quá giới hạn cho phép (" + (maxBytes / 1024) + " KB).",
                "PAYLOAD_TOO_LARGE",
                request.getRequestURI()
        );
        response.getWriter().write(objectMapper.writeValueAsString(body));
    }

    private static final class PayloadLimitExceededException extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private static final class BoundedRequestWrapper extends HttpServletRequestWrapper {
        private final long maxBytes;

        BoundedRequestWrapper(HttpServletRequest request, long maxBytes) {
            super(request);
            this.maxBytes = maxBytes;
        }

        @Override
        public ServletInputStream getInputStream() throws IOException {
            ServletInputStream delegate = super.getInputStream();
            return new ServletInputStream() {
                private long readCount = 0;

                @Override
                public int read() throws IOException {
                    int b = delegate.read();
                    if (b != -1 && ++readCount > maxBytes) {
                        throw new PayloadLimitExceededException();
                    }
                    return b;
                }

                @Override
                public int read(byte[] b, int off, int len) throws IOException {
                    int n = delegate.read(b, off, len);
                    if (n > 0) {
                        readCount += n;
                        if (readCount > maxBytes) {
                            throw new PayloadLimitExceededException();
                        }
                    }
                    return n;
                }

                @Override
                public boolean isFinished() {
                    return delegate.isFinished();
                }

                @Override
                public boolean isReady() {
                    return delegate.isReady();
                }

                @Override
                public void setReadListener(ReadListener readListener) {
                    delegate.setReadListener(readListener);
                }
            };
        }

        @Override
        public BufferedReader getReader() throws IOException {
            String encoding = getCharacterEncoding() != null ? getCharacterEncoding() : StandardCharsets.UTF_8.name();
            return new BufferedReader(new InputStreamReader(getInputStream(), encoding));
        }
    }
}

