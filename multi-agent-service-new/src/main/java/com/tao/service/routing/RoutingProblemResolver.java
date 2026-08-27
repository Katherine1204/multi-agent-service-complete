package com.tao.service.routing;

import com.tao.config.AgentProcessProperties;
import com.tao.config.ProblemResolveProperties;
import com.tao.service.api.ProblemResolver;
import com.tao.service.impl.CustomModelProblemResolver;
import com.tao.service.impl.LlmProblemResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class RoutingProblemResolver implements ProblemResolver {

    private static final String NODE_NAME = "resolve";

    private final LlmProblemResolver llmProblemResolver;
    private final CustomModelProblemResolver customModelProblemResolver;
    private final ProblemResolveProperties problemResolveProperties;
    private final AgentProcessProperties agentProcessProperties;
    private final AgentNodeTimeoutSupport agentNodeTimeoutSupport;

    @Override
    public String resolve(String info, String validAnswersJson) {
        return switch (problemResolveProperties.getMode()) {
            case CUSTOM -> resolveCustomWithFallback(info, validAnswersJson);
            case DUAL -> resolveDual(info, validAnswersJson);
            case LLM -> resolveWithLlmTimeout(info, validAnswersJson);
        };
    }

    private String resolveCustomWithFallback(String info, String validAnswersJson) {
        try {
            return resolveWithCustomTimeout(info, validAnswersJson);
        } catch (Exception e) {
            if (!problemResolveProperties.isFallbackToLlm()) {
                throw e;
            }
            logFallback("custom", "llm", e);
            return resolveWithLlmTimeout(info, validAnswersJson);
        }
    }

    private String resolveDual(String info, String validAnswersJson) {
        String llmResult = null;
        String customResult = null;
        long llmCostMs = -1;
        long customCostMs = -1;

        try {
            long start = System.currentTimeMillis();
            llmResult = resolveWithLlmTimeout(info, validAnswersJson);
            llmCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=llm", NODE_NAME, e);
        }

        try {
            long start = System.currentTimeMillis();
            customResult = resolveWithCustomTimeout(info, validAnswersJson);
            customCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=custom", NODE_NAME, e);
        }

        if (problemResolveProperties.getCompare().isEnabled()) {
            log.info("Problem resolve dual compare: primary={}, llmCostMs={}, customCostMs={}",
                    problemResolveProperties.getPrimary(), llmCostMs, customCostMs);
            if (problemResolveProperties.getCompare().isLogDiff()) {
                log.info("Problem resolve dual compare result: llmResult={}, customResult={}", llmResult, customResult);
            }
        }

        return pickPrimaryResult(llmResult, customResult);
    }

    private String pickPrimaryResult(String llmResult, String customResult) {
        return switch (problemResolveProperties.getPrimary()) {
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

    private String resolveWithCustomTimeout(String info, String validAnswersJson) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "custom",
                agentProcessProperties.getResolve().getTimeoutMs(),
                () -> customModelProblemResolver.resolve(info, validAnswersJson)
        );
    }

    private String resolveWithLlmTimeout(String info, String validAnswersJson) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "llm",
                agentProcessProperties.getResolve().getTimeoutMs(),
                () -> llmProblemResolver.resolve(info, validAnswersJson)
        );
    }
}
