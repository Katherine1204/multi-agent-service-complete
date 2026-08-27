package com.tao.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Data
@Component
@ConfigurationProperties(prefix = "problem.classify")
public class ProblemClassifyProperties {

    private Mode mode = Mode.CUSTOM;
    private ClassifierType primary = ClassifierType.CUSTOM;
    private boolean fallbackToLlm = true;
    private Custom custom = new Custom();
    private Compare compare = new Compare();

    public enum Mode {
        LLM,
        CUSTOM,
        DUAL
    }

    public enum ClassifierType {
        LLM,
        CUSTOM
    }

    @Data
    public static class Custom {
        private String url = "http://127.0.0.1:9001/classify";
        private String apiKey = "";
        private long connectTimeoutMs = 2000;
        private long readTimeoutMs = 120000;
    }

    @Data
    public static class Compare {
        private boolean enabled = true;
        private boolean logDiff = true;
    }
}
