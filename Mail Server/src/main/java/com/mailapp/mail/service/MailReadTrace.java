package com.mailapp.mail.service;

import com.mailapp.exception.MailConnectionException;
import jakarta.mail.FolderClosedException;
import jakarta.mail.StoreClosedException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;

import java.net.SocketTimeoutException;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;

/** Request-scoped stage timings; never records request text, identities or exception messages. */
final class MailReadTrace {
    private static final Logger log = LoggerFactory.getLogger(MailReadTrace.class);
    private final String operation;
    private final long started = System.nanoTime();
    private final Map<String, Long> stages = new LinkedHashMap<>();
    private final Map<String, Object> counts = new LinkedHashMap<>();
    private long stageStarted = started;
    private String stage = "account";
    private Throwable failure;

    MailReadTrace(String operation) {
        this.operation = operation;
    }

    void stage(String next) {
        long now = System.nanoTime();
        stages.merge(stage, TimeUnit.NANOSECONDS.toMillis(now - stageStarted), Long::sum);
        stageStarted = now;
        stage = next;
    }

    void count(String name, Object value) {
        counts.put(name, value);
    }

    void failure(Throwable cause) {
        failure = cause;
    }

    void finish() {
        String failedStage = stage;
        stage("done");
        long elapsed = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - started);
        String correlationId = MDC.get("correlationId");
        if (correlationId == null || !correlationId.matches("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")) {
            correlationId = "unavailable";
        }
        if (failure != null) {
            // Do not log the exception itself: protocol responses may contain
            // mailbox names, addresses, or other personal information.
            log.warn("Mail read correlationId={} operation={} elapsedMs={} failedStage={} errorType={} timeout={} stagesMs={} counts={}",
                    correlationId, operation, elapsed, failedStage, failure.getClass().getSimpleName(), isTimeout(failure), stages, counts);
        } else if (elapsed >= 1000) {
            log.info("Mail read correlationId={} operation={} elapsedMs={} stagesMs={} counts={}", correlationId, operation, elapsed, stages, counts);
        } else {
            log.debug("Mail read correlationId={} operation={} elapsedMs={} stagesMs={} counts={}", correlationId, operation, elapsed, stages, counts);
        }
    }

    static boolean isTimeout(Throwable cause) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = cause; current != null && visited.add(current); current = current.getCause()) {
            if (current instanceof SocketTimeoutException) return true;
            if (current instanceof MailConnectionException mail && mail.getStatus().value() == 504) return true;
        }
        return false;
    }

    static boolean isDisconnected(Throwable cause) {
        Set<Throwable> visited = Collections.newSetFromMap(new IdentityHashMap<>());
        for (Throwable current = cause; current != null && visited.add(current); current = current.getCause()) {
            if (current instanceof FolderClosedException || current instanceof StoreClosedException
                    || current instanceof org.eclipse.angus.mail.iap.ConnectionException
                    || current instanceof java.io.IOException) return true;
        }
        return false;
    }
}
