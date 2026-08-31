package com.tao.service.routing;

import com.tao.cache.QueryResultCache;
import com.tao.config.AgentProcessProperties;
import com.tao.config.ProblemExtractProperties;
import com.tao.service.api.ProblemExtractor;
import com.tao.service.impl.CustomModelProblemExtractor;
import com.tao.service.impl.LlmProblemExtractor;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class RoutingProblemExtractor implements ProblemExtractor {

    private static final String NODE_NAME = "extract";
    static final String CACHE_NAME = "problem-extract";

    private final LlmProblemExtractor llmProblemExtractor;
    private final CustomModelProblemExtractor customModelProblemExtractor;
    private final ProblemExtractProperties problemExtractProperties;
    private final AgentProcessProperties agentProcessProperties;
    private final AgentNodeTimeoutSupport agentNodeTimeoutSupport;
    private final QueryResultCache queryResultCache;

    @Override
    public String extract(String info) {
        return queryResultCache.get(
                CACHE_NAME,
                buildCacheKey(info),
                () -> switch (problemExtractProperties.getMode()) {
                    case CUSTOM -> extractCustomWithFallback(info);
                    case DUAL -> extractDual(info);
                    case LLM -> extractWithLlmTimeout(info);
                }
        );
    }

    private String buildCacheKey(String info) {
        return problemExtractProperties.getMode().name()
                + '\u001f'
                + problemExtractProperties.getPrimary().name()
                + '\u001f'
                + info;
    }

    private String extractCustomWithFallback(String info) {
        try {
            return extractWithCustomTimeout(info);
        } catch (Exception e) {
            if (!problemExtractProperties.isFallbackToLlm()) {
                throw e;
            }
            logFallback("custom", "llm", e);
            return extractWithLlmTimeout(info);
        }
    }

    private String extractDual(String info) {
        String llmResult = null;
        String customResult = null;
        long llmCostMs = -1;
        long customCostMs = -1;

        try {
            long start = System.currentTimeMillis();
            llmResult = extractWithLlmTimeout(info);
            llmCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=llm", NODE_NAME, e);
        }

        try {
            long start = System.currentTimeMillis();
            customResult = extractWithCustomTimeout(info);
            customCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=custom", NODE_NAME, e);
        }

        if (problemExtractProperties.getCompare().isEnabled()) {
            log.info("Problem extract dual compare: primary={}, llmCostMs={}, customCostMs={}",
                    problemExtractProperties.getPrimary(), llmCostMs, customCostMs);
            if (problemExtractProperties.getCompare().isLogDiff()) {
                log.info("Problem extract dual compare result: llmResult={}, customResult={}", llmResult, customResult);
            }
        }

        return pickPrimaryResult(llmResult, customResult);
    }

    private String pickPrimaryResult(String llmResult, String customResult) {
        return switch (problemExtractProperties.getPrimary()) {
            case CUSTOM -> hasUsableResult(customResult) ? customResult : fallbackOrEmpty(llmResult);
            case LLM -> hasUsableResult(llmResult) ? llmResult : fallbackOrEmpty(customResult);
        };
    }

    private String fallbackOrEmpty(String alternate) {
        return hasUsableResult(alternate) ? alternate : "[]";
    }

    private boolean hasUsableResult(String result) {
        return result != null && !result.isBlank() && !"[]".equals(result.trim());
    }

    private void logFallback(String fromBackend, String toBackend, Exception e) {
        log.warn(
                "Agent node fallback triggered: node={}, fromBackend={}, toBackend={}, reasonType={}, reasonMessage={}",
                NODE_NAME,
                fromBackend,
                toBackend,
                e.getClass().getSimpleName(),
                e.getMessage(),
                e
        );
    }

    private String extractWithCustomTimeout(String info) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "custom",
                agentProcessProperties.getExtract().getTimeoutMs(),
                () -> customModelProblemExtractor.extract(info)
        );
    }

    private String extractWithLlmTimeout(String info) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "llm",
                agentProcessProperties.getExtract().getTimeoutMs(),
                () -> llmProblemExtractor.extract(info)
        );
    }
}
