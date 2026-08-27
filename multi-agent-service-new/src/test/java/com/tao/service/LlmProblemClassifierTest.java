package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.agent.SingleProblemClassifyWithRagAgent;
import com.tao.service.impl.LlmProblemClassifier;
import com.tao.service.normalize.ProblemClassifyNormalizer;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LlmProblemClassifierTest {

    private static final String KEY_TARGET_PROBLEM = "针对的问题";
    private static final String KEY_CONFIDENCE = "confidence";
    private static final String KEY_CONFIDENCE_REASON = "confidenceReason";
    private static final String KEY_REVIEW_STATUS = "reviewStatus";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldMergeSingleProblemResultsAndOnlyFlagLowConfidenceForReview() throws Exception {
        SingleProblemClassifyWithRagAgent agent =
                mock(SingleProblemClassifyWithRagAgent.class);
        ProblemClassifyNormalizer normalizer =
                new ProblemClassifyNormalizer(objectMapper);
        LlmProblemClassifier classifier =
                new LlmProblemClassifier(agent, normalizer, objectMapper);

        when(agent.classifySingleProblemWithRag(anyString(), anyString()))
                .thenAnswer(invocation -> {
                    String problemJson = invocation.getArgument(1);
                    String problem = objectMapper.readTree(problemJson).path("问题").asText();
                    if ("资费是否上涨".equals(problem)) {
                        return """
                                [
                                  {
                                    "针对的问题": "资费是否上涨",
                                    "问题大类编号": "05",
                                    "问题小类编号": "001",
                                    "confidence": "high",
                                    "confidenceReason": "不应保留的旧原因"
                                  }
                                ]
                                """;
                    }
                    return """
                            [
                              {
                                "针对的问题": "是否额外扣费",
                                "问题大类编号": "05",
                                "问题小类编号": "002",
                                "confidence": "low",
                                "confidenceReason": "  两个费用类候选的匹配依据接近  "
                              }
                            ]
                            """;
                });

        String problems = """
                [
                  {"问题": "资费是否上涨", "原文摘要": "摘要一", "解释": "解释一"},
                  {"问题": "是否额外扣费", "原文摘要": "摘要二", "解释": "解释二"}
                ]
                """;

        try {
            JsonNode result = objectMapper.readTree(
                    classifier.classify("客服与客户的对话", problems));

            assertEquals(2, result.size());
            JsonNode high = result.get(0);
            JsonNode low = result.get(1);
            assertAll(
                    () -> assertEquals("资费是否上涨", high.path(KEY_TARGET_PROBLEM).asText()),
                    () -> assertEquals("high", high.path(KEY_CONFIDENCE).asText()),
                    () -> assertEquals("", high.path(KEY_CONFIDENCE_REASON).asText()),
                    () -> assertTrue(high.has(KEY_REVIEW_STATUS)),
                    () -> assertEquals("", high.path(KEY_REVIEW_STATUS).asText()),
                    () -> assertFalse("需人工复核".equals(high.path(KEY_REVIEW_STATUS).asText())),
                    () -> assertEquals("是否额外扣费", low.path(KEY_TARGET_PROBLEM).asText()),
                    () -> assertEquals("low", low.path(KEY_CONFIDENCE).asText()),
                    () -> assertEquals(
                            "两个费用类候选的匹配依据接近",
                            low.path(KEY_CONFIDENCE_REASON).asText()
                    ),
                    () -> assertEquals("需人工复核", low.path(KEY_REVIEW_STATUS).asText())
            );

            ArgumentCaptor<String> problemCaptor = ArgumentCaptor.forClass(String.class);
            verify(agent, times(2))
                    .classifySingleProblemWithRag(anyString(), problemCaptor.capture());
            List<String> classifiedProblems = problemCaptor.getAllValues();
            Set<String> classifiedProblemNames = new HashSet<>();
            for (String classifiedProblem : classifiedProblems) {
                classifiedProblemNames.add(
                        objectMapper.readTree(classifiedProblem).path("问题").asText());
            }
            assertEquals(
                    Set.of("资费是否上涨", "是否额外扣费"),
                    classifiedProblemNames
            );
        } finally {
            classifier.shutdownExecutor();
        }
    }
}
