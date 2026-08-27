package com.tao.service.routing;

import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;

@Slf4j
@Component
public class AgentNodeTimeoutSupport {

    private final ExecutorService executor = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().name("agent-node-timeout-", 0).factory()
    );

    public <T> T execute(String nodeName, String backendName, long timeoutMs, Supplier<T> supplier) {
        long startedAtMs = System.currentTimeMillis();
        long startedAtNanos = System.nanoTime();
        log.info("Agent node execution started: node={}, backend={}, startedAtMs={}, timeoutMs={}",
                nodeName, backendName, startedAtMs, timeoutMs);

        if (timeoutMs <= 0) {
            try {
                T result = supplier.get();
                logCompletion(nodeName, backendName, startedAtMs, startedAtNanos, false, "success", null);
                return result;
            } catch (RuntimeException e) {
                logCompletion(nodeName, backendName, startedAtMs, startedAtNanos, false, "failure", e);
                throw e;
            }
        }

        Future<T> future = executor.submit(supplier::get);
        try {
            T result = future.get(timeoutMs, TimeUnit.MILLISECONDS);
            logCompletion(nodeName, backendName, startedAtMs, startedAtNanos, false, "success", null);
            return result;
        } catch (TimeoutException e) {
            future.cancel(true);
            logCompletion(nodeName, backendName, startedAtMs, startedAtNanos, true, "timeout", e);
            throw new AgentNodeTimeoutException(nodeName, backendName, timeoutMs, e);
        } catch (InterruptedException e) {
            future.cancel(true);
            Thread.currentThread().interrupt();
            logCompletion(nodeName, backendName, startedAtMs, startedAtNanos, false, "interrupted", e);
            throw new IllegalStateException(
                    "Waiting for agent node result was interrupted: node=%s, backend=%s"
                            .formatted(nodeName, backendName),
                    e
            );
        } catch (ExecutionException e) {
            Throwable cause = e.getCause();
            logCompletion(nodeName, backendName, startedAtMs, startedAtNanos, false, "failure", cause);
            if (cause instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException(
                    "Agent node execution failed: node=%s, backend=%s".formatted(nodeName, backendName),
                    cause
            );
        }
    }

    private void logCompletion(
            String nodeName,
            String backendName,
            long startedAtMs,
            long startedAtNanos,
            boolean timedOut,
            String status,
            Throwable error
    ) {
        long finishedAtMs = System.currentTimeMillis();
        long durationMs = TimeUnit.NANOSECONDS.toMillis(Math.max(0L, System.nanoTime() - startedAtNanos));
        if (error == null) {
            log.info(
                    "Agent node execution finished: node={}, backend={}, status={}, startedAtMs={}, finishedAtMs={}, durationMs={}, timedOut={}",
                    nodeName,
                    backendName,
                    status,
                    startedAtMs,
                    finishedAtMs,
                    durationMs,
                    timedOut
            );
            return;
        }

        log.warn(
                "Agent node execution finished: node={}, backend={}, status={}, startedAtMs={}, finishedAtMs={}, durationMs={}, timedOut={}, errorType={}, errorMessage={}",
                nodeName,
                backendName,
                status,
                startedAtMs,
                finishedAtMs,
                durationMs,
                timedOut,
                error.getClass().getSimpleName(),
                error.getMessage(),
                error
        );
    }

    @PreDestroy
    void shutdown() {
        executor.shutdownNow();
    }
}
