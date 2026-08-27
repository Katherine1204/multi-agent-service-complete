package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.service.api.AnswerValidator;
import com.tao.service.api.ProblemClassifier;
import com.tao.service.api.ProblemExtractor;
import com.tao.service.api.ProblemResolver;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class MultiAgentServiceConfidencePropagationTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldRestoreLowConfidenceMetadataAfterDownstreamAgentsDropIt() throws Exception {
        ProblemExtractor problemExtractor = mock(ProblemExtractor.class);
        ProblemClassifier problemClassifier = mock(ProblemClassifier.class);
        AnswerValidator answerValidator = mock(AnswerValidator.class);
        ProblemResolver problemResolver = mock(ProblemResolver.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

        when(problemExtractor.extract(anyString())).thenReturn("""
                [
                  {
                    "问题": "套餐资费是否会上涨",
                    "原文摘要": "客户询问套餐价格",
                    "解释": "客户对资费存在疑问"
                  }
                ]
                """);
        when(problemClassifier.classify(anyString(), anyString())).thenReturn("""
                [
                  {
                    "针对的问题": "套餐资费是否会上涨",
                    "问题大类编号": "01",
                    "问题大类名称": "套餐资费",
                    "问题小类编号": "0101",
                    "问题小类名称": "资费疑问",
                    "客服回答": "费用保持不变",
                    "原文摘要": "客户询问套餐价格",
                    "解释": "客户对资费存在疑问",
                    "confidence": "low",
                    "confidenceReason": "知识库中存在两个相近的资费分类",
                    "reviewStatus": "需人工复核"
                  }
                ]
                """);

        // 下游 Agent 按旧协议重建字段，故意不回显分类置信度元数据。
        when(answerValidator.validate(anyString(), anyString())).thenReturn("""
                [
                  {
                    "针对的问题": "套餐资费是否会上涨",
                    "问题大类编号": "01",
                    "问题大类名称": "套餐资费",
                    "问题小类编号": "0101",
                    "问题小类名称": "资费疑问",
                    "客服回答": "费用保持不变",
                    "判断回答是否有效": "是",
                    "判断原因": "回答与问题相关",
                    "原文摘要": "客户询问套餐价格",
                    "解释": "客户对资费存在疑问"
                  }
                ]
                """);
        when(problemResolver.resolve(anyString(), anyString())).thenReturn("""
                [
                  {
                    "针对的问题": "套餐资费是否会上涨",
                    "问题大类编号": "01",
                    "问题大类名称": "套餐资费",
                    "问题小类编号": "0101",
                    "问题小类名称": "资费疑问",
                    "客服回答": "费用保持不变",
                    "判断回答是否有效": "是",
                    "判断原因": "回答与问题相关",
                    "判断是否解决问题": "是",
                    "解决问题的判断原因": "客服明确回答了资费问题",
                    "原文摘要": "客户询问套餐价格",
                    "解释": "客户对资费存在疑问"
                  }
                ]
                """);

        MultiAgentService service = new MultiAgentService(
                answerValidator,
                problemExtractor,
                problemClassifier,
                problemResolver,
                objectMapper,
                jdbcTemplate
        );

        JsonNode result = objectMapper.readTree(service.multiAgentProcess("客户：套餐会涨价吗？客服：费用保持不变。"));

        assertTrue(result.isArray());
        assertEquals(1, result.size());
        assertEquals("low", result.get(0).path("confidence").asText());
        assertEquals(
                "知识库中存在两个相近的资费分类",
                result.get(0).path("confidenceReason").asText()
        );
        assertEquals("需人工复核", result.get(0).path("reviewStatus").asText());
    }

    @Test
    void shouldUseMostConservativeConfidenceForDuplicateClassificationKeys() throws Exception {
        ProblemExtractor problemExtractor = mock(ProblemExtractor.class);
        ProblemClassifier problemClassifier = mock(ProblemClassifier.class);
        AnswerValidator answerValidator = mock(AnswerValidator.class);
        ProblemResolver problemResolver = mock(ProblemResolver.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

        when(problemExtractor.extract(anyString())).thenReturn("""
                [
                  {"问题": "重复的资费问题"},
                  {"问题": "重复的资费问题"}
                ]
                """);
        when(problemClassifier.classify(anyString(), anyString())).thenReturn("""
                [
                  {
                    "针对的问题": "重复的资费问题",
                    "问题大类编号": "01",
                    "问题大类名称": "套餐资费",
                    "问题小类编号": "0101",
                    "问题小类名称": "资费疑问",
                    "confidence": "high",
                    "confidenceReason": ""
                  },
                  {
                    "针对的问题": "重复的资费问题",
                    "问题大类编号": "01",
                    "问题大类名称": "套餐资费",
                    "问题小类编号": "0101",
                    "问题小类名称": "资费疑问",
                    "confidence": "low",
                    "confidenceReason": "同一问题存在冲突的分类判断"
                  }
                ]
                """);
        when(answerValidator.validate(anyString(), anyString())).thenReturn("""
                [
                  {
                    "针对的问题": "重复的资费问题",
                    "问题大类编号": "01",
                    "问题大类名称": "套餐资费",
                    "问题小类编号": "0101",
                    "问题小类名称": "资费疑问",
                    "判断回答是否有效": "否",
                    "判断原因": "第一条"
                  },
                  {
                    "针对的问题": "重复的资费问题",
                    "问题大类编号": "01",
                    "问题大类名称": "套餐资费",
                    "问题小类编号": "0101",
                    "问题小类名称": "资费疑问",
                    "判断回答是否有效": "否",
                    "判断原因": "第二条"
                  }
                ]
                """);

        MultiAgentService service = new MultiAgentService(
                answerValidator,
                problemExtractor,
                problemClassifier,
                problemResolver,
                objectMapper,
                jdbcTemplate
        );

        JsonNode result = objectMapper.readTree(service.multiAgentProcess("重复问题对话"));

        assertEquals(2, result.size());
        for (JsonNode item : result) {
            assertEquals("low", item.path("confidence").asText());
            assertEquals(
                    "同一问题存在冲突的分类判断",
                    item.path("confidenceReason").asText()
            );
            assertEquals("需人工复核", item.path("reviewStatus").asText());
        }
    }

    @Test
    void shouldFailClosedWhenDownstreamResultCannotBeMatchedToClassificationMetadata()
            throws Exception {
        ProblemExtractor problemExtractor = mock(ProblemExtractor.class);
        ProblemClassifier problemClassifier = mock(ProblemClassifier.class);
        AnswerValidator answerValidator = mock(AnswerValidator.class);
        ProblemResolver problemResolver = mock(ProblemResolver.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);

        when(problemExtractor.extract(anyString())).thenReturn("""
                [
                  {"问题": "重复的问题"},
                  {"问题": "重复的问题"}
                ]
                """);
        when(problemClassifier.classify(anyString(), anyString())).thenReturn("""
                [
                  {
                    "针对的问题": "重复的问题",
                    "问题大类编号": "01",
                    "问题小类编号": "0101",
                    "confidence": "high",
                    "confidenceReason": ""
                  },
                  {
                    "针对的问题": "重复的问题",
                    "问题大类编号": "02",
                    "问题小类编号": "0201",
                    "confidence": "low",
                    "confidenceReason": "第二个分类依据不足"
                  }
                ]
                """);
        when(answerValidator.validate(anyString(), anyString())).thenReturn("""
                [
                  {
                    "针对的问题": "重复的问题",
                    "问题大类编号": "99",
                    "问题小类编号": "9901",
                    "判断回答是否有效": "否",
                    "判断原因": "下游合并后无法关联",
                    "confidence": "high",
                    "confidenceReason": "下游伪造的高置信度原因",
                    "reviewStatus": ""
                  }
                ]
                """);

        MultiAgentService service = new MultiAgentService(
                answerValidator,
                problemExtractor,
                problemClassifier,
                problemResolver,
                objectMapper,
                jdbcTemplate
        );

        JsonNode result = objectMapper.readTree(service.multiAgentProcess("重复问题对话"));

        assertEquals(1, result.size());
        assertEquals("low", result.get(0).path("confidence").asText());
        assertEquals(
                "无法可靠关联原始分类置信度信息，请人工核对分类结果。",
                result.get(0).path("confidenceReason").asText()
        );
        assertEquals("需人工复核", result.get(0).path("reviewStatus").asText());
    }
}
