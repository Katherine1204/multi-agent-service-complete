package com.tao.service.routing;

import com.tao.cache.QueryResultCache;
import com.tao.config.AgentProcessProperties;
import com.tao.config.ProblemClassifyProperties;
import com.tao.service.api.ProblemClassifier;
import com.tao.service.impl.CustomModelProblemClassifier;
import com.tao.service.impl.LlmProblemClassifier;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class RoutingProblemClassifier implements ProblemClassifier {

    private static final String NODE_NAME = "classify";
    static final String CACHE_NAME = "problem-classify";

    private final LlmProblemClassifier llmProblemClassifier;
    private final CustomModelProblemClassifier customModelProblemClassifier;
    private final ProblemClassifyProperties problemClassifyProperties;
    private final AgentProcessProperties agentProcessProperties;
    private final AgentNodeTimeoutSupport agentNodeTimeoutSupport;
    private final QueryResultCache queryResultCache;

    @Override
    public String classify(String info, String problemExactJson) {
        return queryResultCache.get(
                CACHE_NAME,
                buildCacheKey(info, problemExactJson),
                () -> switch (problemClassifyProperties.getMode()) {
                    case CUSTOM -> classifyCustomWithFallback(info, problemExactJson);
                    case DUAL -> classifyDual(info, problemExactJson);
                    case LLM -> classifyWithLlmTimeout(info, problemExactJson);
                }
        );
    }

    private String buildCacheKey(String info, String problemExactJson) {
        return problemClassifyProperties.getMode().name()
                + '\u001f'
                + problemClassifyProperties.getPrimary().name()
                + '\u001f'
                + info
                + '\u001f'
                + problemExactJson;
    }

    private String classifyCustomWithFallback(String info, String problemExactJson) {
        try {
            return classifyWithCustomTimeout(info, problemExactJson);
        } catch (Exception e) {
            if (!problemClassifyProperties.isFallbackToLlm()) {
                throw e;
            }
            logFallback("custom", "llm", e);
            return classifyWithLlmTimeout(info, problemExactJson);
        }
    }

    private String classifyDual(String info, String problemExactJson) {
        String llmResult = null;
        String customResult = null;
        long llmCostMs = -1;
        long customCostMs = -1;

        try {
            long start = System.currentTimeMillis();
            llmResult = classifyWithLlmTimeout(info, problemExactJson);
            llmCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=llm", NODE_NAME, e);
        }

        try {
            long start = System.currentTimeMillis();
            customResult = classifyWithCustomTimeout(info, problemExactJson);
            customCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=custom", NODE_NAME, e);
        }

        if (problemClassifyProperties.getCompare().isEnabled()) {
            log.info("Problem classify dual compare: primary={}, llmCostMs={}, customCostMs={}",
                    problemClassifyProperties.getPrimary(), llmCostMs, customCostMs);
            if (problemClassifyProperties.getCompare().isLogDiff()) {
                log.info("Problem classify dual compare result: llmResult={}, customResult={}", llmResult, customResult);
            }
        }

        return pickPrimaryResult(llmResult, customResult);
    }

    private String pickPrimaryResult(String llmResult, String customResult) {
        return switch (problemClassifyProperties.getPrimary()) {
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

    private String classifyWithCustomTimeout(String info, String problemExactJson) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "custom",
                agentProcessProperties.getClassify().getTimeoutMs(),
                () -> customModelProblemClassifier.classify(info, problemExactJson)
        );
    }

    private String classifyWithLlmTimeout(String info, String problemExactJson) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "llm",
                agentProcessProperties.getClassify().getTimeoutMs(),
                () -> llmProblemClassifier.classify(info, problemExactJson)
        );
    }
}
