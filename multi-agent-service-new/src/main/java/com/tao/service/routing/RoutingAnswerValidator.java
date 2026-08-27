package com.tao.service.routing;

import com.tao.config.AgentProcessProperties;
import com.tao.config.AnswerValidateProperties;
import com.tao.service.api.AnswerValidator;
import com.tao.service.impl.CustomModelAnswerValidator;
import com.tao.service.impl.LlmAnswerValidator;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Primary;
import org.springframework.stereotype.Component;

@Slf4j
@Primary
@Component
@RequiredArgsConstructor
public class RoutingAnswerValidator implements AnswerValidator {

    private static final String NODE_NAME = "validate";

    private final LlmAnswerValidator llmAnswerValidator;
    private final CustomModelAnswerValidator customModelAnswerValidator;
    private final AnswerValidateProperties answerValidateProperties;
    private final AgentProcessProperties agentProcessProperties;
    private final AgentNodeTimeoutSupport agentNodeTimeoutSupport;

    @Override
    public String validate(String info, String ragClassifyResult) {
        return switch (answerValidateProperties.getMode()) {
            case CUSTOM -> validateCustomWithFallback(info, ragClassifyResult);
            case DUAL -> validateDual(info, ragClassifyResult);
            case LLM -> validateWithLlmTimeout(info, ragClassifyResult);
        };
    }

    private String validateCustomWithFallback(String info, String ragClassifyResult) {
        try {
            return validateWithCustomTimeout(info, ragClassifyResult);
        } catch (Exception e) {
            if (!answerValidateProperties.isFallbackToLlm()) {
                throw e;
            }
            logFallback("custom", "llm", e);
            return validateWithLlmTimeout(info, ragClassifyResult);
        }
    }

    private String validateDual(String info, String ragClassifyResult) {
        String llmResult = null;
        String customResult = null;
        long llmCostMs = -1;
        long customCostMs = -1;

        try {
            long start = System.currentTimeMillis();
            llmResult = validateWithLlmTimeout(info, ragClassifyResult);
            llmCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=llm", NODE_NAME, e);
        }

        try {
            long start = System.currentTimeMillis();
            customResult = validateWithCustomTimeout(info, ragClassifyResult);
            customCostMs = System.currentTimeMillis() - start;
        } catch (Exception e) {
            log.warn("Agent node execution failed in dual mode: node={}, backend=custom", NODE_NAME, e);
        }

        if (answerValidateProperties.getCompare().isEnabled()) {
            log.info("Answer validate dual compare: primary={}, llmCostMs={}, customCostMs={}",
                    answerValidateProperties.getPrimary(), llmCostMs, customCostMs);
            if (answerValidateProperties.getCompare().isLogDiff()) {
                log.info("Answer validate dual compare result: llmResult={}, customResult={}", llmResult, customResult);
            }
        }

        return pickPrimaryResult(llmResult, customResult);
    }

    private String pickPrimaryResult(String llmResult, String customResult) {
        return switch (answerValidateProperties.getPrimary()) {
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

    private String validateWithCustomTimeout(String info, String ragClassifyResult) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "custom",
                agentProcessProperties.getValidate().getTimeoutMs(),
                () -> customModelAnswerValidator.validate(info, ragClassifyResult)
        );
    }

    private String validateWithLlmTimeout(String info, String ragClassifyResult) {
        return agentNodeTimeoutSupport.execute(
                NODE_NAME,
                "llm",
                agentProcessProperties.getValidate().getTimeoutMs(),
                () -> llmAnswerValidator.validate(info, ragClassifyResult)
        );
    }
}
