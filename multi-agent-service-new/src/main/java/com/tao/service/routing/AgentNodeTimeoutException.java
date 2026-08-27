package com.tao.service.routing;

public class AgentNodeTimeoutException extends RuntimeException {

    public AgentNodeTimeoutException(String nodeName, String backendName, long timeoutMs, Throwable cause) {
        super("Agent node timed out: node=%s, backend=%s, timeoutMs=%d"
                .formatted(nodeName, backendName, timeoutMs), cause);
    }
}
