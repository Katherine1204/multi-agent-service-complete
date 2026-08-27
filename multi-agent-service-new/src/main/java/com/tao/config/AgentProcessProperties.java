package com.tao.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "agent.process")
public class AgentProcessProperties {

    private Node extract = new Node(125000L);
    private Node classify = new Node(125000L);
    private Node validate = new Node(125000L);
    private Node resolve = new Node(125000L);

    @Data
    public static class Node {
        private long timeoutMs = 125000L;

        public Node() {
        }

        public Node(long timeoutMs) {
            this.timeoutMs = timeoutMs;
        }
    }
}
