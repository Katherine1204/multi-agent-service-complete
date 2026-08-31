package com.tao.service.routing;

import com.tao.cache.QueryResultCache;
import com.tao.config.AgentProcessProperties;
import com.tao.config.AnswerValidateProperties;
import com.tao.config.ProblemClassifyProperties;
import com.tao.config.ProblemExtractProperties;
import com.tao.config.ProblemResolveProperties;
import com.tao.service.impl.CustomModelAnswerValidator;
import com.tao.service.impl.CustomModelProblemClassifier;
import com.tao.service.impl.CustomModelProblemExtractor;
import com.tao.service.impl.CustomModelProblemResolver;
import com.tao.service.impl.LlmAnswerValidator;
import com.tao.service.impl.LlmProblemClassifier;
import com.tao.service.impl.LlmProblemExtractor;
import com.tao.service.impl.LlmProblemResolver;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.junit.jupiter.api.extension.ExtendWith;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(OutputCaptureExtension.class)
class AgentNodeTimeoutRoutingTest {

    @Test
    void extractShouldFallbackToLlmWhenCustomTimesOut(CapturedOutput output) throws Exception {
        LlmProblemExtractor llmProblemExtractor = mock(LlmProblemExtractor.class);
        CustomModelProblemExtractor customModelProblemExtractor = mock(CustomModelProblemExtractor.class);
        ProblemExtractProperties properties = new ProblemExtractProperties();
        properties.setMode(ProblemExtractProperties.Mode.CUSTOM);
        properties.setFallbackToLlm(true);

        AgentProcessProperties agentProcessProperties = new AgentProcessProperties();
        agentProcessProperties.getExtract().setTimeoutMs(30L);

        when(customModelProblemExtractor.extract(anyString())).thenAnswer(invocation -> {
            Thread.sleep(200L);
            return "custom";
        });
        when(llmProblemExtractor.extract(anyString())).thenReturn("llm");

        AgentNodeTimeoutSupport support = new AgentNodeTimeoutSupport();
        try {
            RoutingProblemExtractor routingProblemExtractor = new RoutingProblemExtractor(
                    llmProblemExtractor,
                    customModelProblemExtractor,
                    properties,
                    agentProcessProperties,
                    support,
                    new QueryResultCache()
            );

            assertEquals("llm", routingProblemExtractor.extract("info"));
            verify(llmProblemExtractor).extract("info");
            assertTrue(output.getOut().contains("node=extract"));
            assertTrue(output.getOut().contains("backend=custom"));
        } finally {
            support.shutdown();
        }
    }

    @Test
    void classifyShouldFallbackToLlmWhenCustomTimesOut() throws Exception {
        LlmProblemClassifier llmProblemClassifier = mock(LlmProblemClassifier.class);
        CustomModelProblemClassifier customModelProblemClassifier = mock(CustomModelProblemClassifier.class);
        ProblemClassifyProperties properties = new ProblemClassifyProperties();
        properties.setMode(ProblemClassifyProperties.Mode.CUSTOM);
        properties.setFallbackToLlm(true);

        AgentProcessProperties agentProcessProperties = new AgentProcessProperties();
        agentProcessProperties.getClassify().setTimeoutMs(30L);

        when(customModelProblemClassifier.classify(anyString(), anyString())).thenAnswer(invocation -> {
            Thread.sleep(200L);
            return "custom";
        });
        when(llmProblemClassifier.classify(anyString(), anyString())).thenReturn("llm");

        AgentNodeTimeoutSupport support = new AgentNodeTimeoutSupport();
        try {
            RoutingProblemClassifier routingProblemClassifier = new RoutingProblemClassifier(
                    llmProblemClassifier,
                    customModelProblemClassifier,
                    properties,
                    agentProcessProperties,
                    support,
                    new QueryResultCache()
            );

            assertEquals("llm", routingProblemClassifier.classify("info", "problem"));
            verify(llmProblemClassifier).classify("info", "problem");
        } finally {
            support.shutdown();
        }
    }

    @Test
    void validateShouldFallbackToLlmWhenCustomTimesOut() throws Exception {
        LlmAnswerValidator llmAnswerValidator = mock(LlmAnswerValidator.class);
        CustomModelAnswerValidator customModelAnswerValidator = mock(CustomModelAnswerValidator.class);
        AnswerValidateProperties properties = new AnswerValidateProperties();
        properties.setMode(AnswerValidateProperties.Mode.CUSTOM);
        properties.setFallbackToLlm(true);

        AgentProcessProperties agentProcessProperties = new AgentProcessProperties();
        agentProcessProperties.getValidate().setTimeoutMs(30L);

        when(customModelAnswerValidator.validate(anyString(), anyString())).thenAnswer(invocation -> {
            Thread.sleep(200L);
            return "custom";
        });
        when(llmAnswerValidator.validate(anyString(), anyString())).thenReturn("llm");

        AgentNodeTimeoutSupport support = new AgentNodeTimeoutSupport();
        try {
            RoutingAnswerValidator routingAnswerValidator = new RoutingAnswerValidator(
                    llmAnswerValidator,
                    customModelAnswerValidator,
                    properties,
                    agentProcessProperties,
                    support
            );

            assertEquals("llm", routingAnswerValidator.validate("info", "classified"));
            verify(llmAnswerValidator).validate("info", "classified");
        } finally {
            support.shutdown();
        }
    }

    @Test
    void resolveShouldFallbackToLlmWhenCustomTimesOut() throws Exception {
        LlmProblemResolver llmProblemResolver = mock(LlmProblemResolver.class);
        CustomModelProblemResolver customModelProblemResolver = mock(CustomModelProblemResolver.class);
        ProblemResolveProperties properties = new ProblemResolveProperties();
        properties.setMode(ProblemResolveProperties.Mode.CUSTOM);
        properties.setFallbackToLlm(true);

        AgentProcessProperties agentProcessProperties = new AgentProcessProperties();
        agentProcessProperties.getResolve().setTimeoutMs(30L);

        when(customModelProblemResolver.resolve(anyString(), anyString())).thenAnswer(invocation -> {
            Thread.sleep(200L);
            return "custom";
        });
        when(llmProblemResolver.resolve(anyString(), anyString())).thenReturn("llm");

        AgentNodeTimeoutSupport support = new AgentNodeTimeoutSupport();
        try {
            RoutingProblemResolver routingProblemResolver = new RoutingProblemResolver(
                    llmProblemResolver,
                    customModelProblemResolver,
                    properties,
                    agentProcessProperties,
                    support
            );

            assertEquals("llm", routingProblemResolver.resolve("info", "validated"));
            verify(llmProblemResolver).resolve("info", "validated");
        } finally {
            support.shutdown();
        }
    }
}
