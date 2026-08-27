package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.dto.QcRespItem;
import com.tao.service.api.AnswerValidator;
import com.tao.service.api.ProblemClassifier;
import com.tao.service.api.ProblemExtractor;
import com.tao.service.api.ProblemResolver;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class MultiAgentServiceTest {

    private static final String INFO = "客服：不会额外收费，只是套餐说明。";

    @Mock
    private AnswerValidator answerValidator;

    @Mock
    private ProblemExtractor problemExtractor;

    @Mock
    private ProblemClassifier problemClassifier;

    @Mock
    private ProblemResolver problemResolver;

    @Mock
    private JdbcTemplate jdbcTemplate;

    private ObjectMapper objectMapper;
    private MultiAgentService multiAgentService;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        multiAgentService = new MultiAgentService(
                answerValidator,
                problemExtractor,
                problemClassifier,
                problemResolver,
                objectMapper,
                jdbcTemplate
        );
    }

    @Test
    void multiAgentProcessShouldPersistResolvedSuccessCase() throws Exception {
        String extracted = """
                [
                  {
                    "问题": "是否会额外收费",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用"
                  }
                ]
                """;
        String classified = """
                [
                  {
                    "针对的问题": "是否会额外收费",
                    "问题大类编号": "05",
                    "问题大类名称": "资费说明",
                    "问题小类编号": "003",
                    "问题小类名称": "后续费用",
                    "客服回答": "不会额外收费，只是套餐说明。",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用",
                    "confidence": " high ",
                    "confidenceReason": "不应保留的旧原因"
                  }
                ]
                """;
        String validated = """
                [
                  {
                    "针对的问题": "是否会额外收费",
                    "问题大类编号": "05",
                    "问题大类名称": "资费说明",
                    "问题小类编号": "003",
                    "问题小类名称": "后续费用",
                    "客服回答": "不会额外收费，只是套餐说明。",
                    "判断回答是否有效": "是",
                    "判断原因": "回答直接覆盖了客户问题",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用"
                  }
                ]
                """;
        String resolved = """
                [
                  {
                    "针对的问题": "是否会额外收费",
                    "问题大类编号": "05",
                    "问题大类名称": "资费说明",
                    "问题小类编号": "003",
                    "问题小类名称": "后续费用",
                    "客服回答": "不会额外收费，只是套餐说明。",
                    "判断回答是否有效": "是",
                    "判断原因": "回答直接覆盖了客户问题",
                    "判断是否解决问题": "是",
                    "解决问题的判断原因": "客服明确说明没有额外收费",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用"
                  }
                ]
                """;

        when(problemExtractor.extract(INFO)).thenReturn(extracted);
        when(problemClassifier.classify(anyString(), anyString())).thenReturn(classified);
        when(answerValidator.validate(anyString(), anyString())).thenReturn(validated);
        when(problemResolver.resolve(anyString(), anyString())).thenReturn(resolved);

        String result = multiAgentService.multiAgentProcess(INFO);

        JsonNode root = objectMapper.readTree(result);
        assertEquals(1, root.size());
        assertEquals("high", root.get(0).path("confidence").asText());
        assertEquals("", root.get(0).path("confidenceReason").asText());
        assertEquals("", root.get(0).path("reviewStatus").asText());
        assertEquals("是", root.get(0).path("判断是否解决问题").asText());

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(
                sqlCaptor.capture(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
        );
        assertTrue(sqlCaptor.getValue().contains("INSERT INTO success_cases"));
    }

    @Test
    void multiAgentProcessShouldPersistInvalidAnswerWithoutCallingResolver() throws Exception {
        String extracted = """
                [
                  {
                    "问题": "是否会额外收费",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用"
                  }
                ]
                """;
        String classified = """
                [
                  {
                    "针对的问题": "是否会额外收费",
                    "问题大类编号": "00",
                    "问题大类名称": "新分类",
                    "问题小类编号": "000",
                    "问题小类名称": "新分类",
                    "客服回答": "这个我不清楚。",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用",
                    "confidence": "medium",
                    "confidenceReason": ""
                  }
                ]
                """;
        String validated = """
                [
                  {
                    "针对的问题": "是否会额外收费",
                    "问题大类编号": "00",
                    "问题大类名称": "新分类",
                    "问题小类编号": "000",
                    "问题小类名称": "新分类",
                    "客服回答": "这个我不清楚。",
                    "判断回答是否有效": "否",
                    "判断原因": "客服没有给出可执行答复",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用"
                  }
                ]
                """;

        when(problemExtractor.extract(INFO)).thenReturn(extracted);
        when(problemClassifier.classify(anyString(), anyString())).thenReturn(classified);
        when(answerValidator.validate(anyString(), anyString())).thenReturn(validated);

        String result = multiAgentService.multiAgentProcess(INFO);

        JsonNode root = objectMapper.readTree(result);
        assertEquals(1, root.size());
        assertEquals("low", root.get(0).path("confidence").asText());
        assertEquals("未匹配到现有分类知识，已归入新分类，请人工确认。", root.get(0).path("confidenceReason").asText());
        assertEquals("需人工复核", root.get(0).path("reviewStatus").asText());
        assertEquals("否", root.get(0).path("判断回答是否有效").asText());

        verify(problemResolver, never()).resolve(anyString(), anyString());

        ArgumentCaptor<String> sqlCaptor = ArgumentCaptor.forClass(String.class);
        verify(jdbcTemplate).update(
                sqlCaptor.capture(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any(),
                any()
        );
        assertTrue(sqlCaptor.getValue().contains("INSERT INTO failed_cases"));
    }

    @Test
    void buildQcRespListShouldPreferResolvedReasonThenAnswer() {
        String finalResult = """
                [
                  {
                    "针对的问题": "是否会额外收费",
                    "问题大类编号": "05",
                    "问题大类名称": "资费说明",
                    "问题小类编号": "003",
                    "问题小类名称": "后续费用",
                    "客服回答": "不会额外收费，只是套餐说明。",
                    "判断回答是否有效": "是",
                    "判断原因": "回答直接覆盖了客户问题",
                    "判断是否解决问题": "否",
                    "解决问题的判断原因": "客服解释不够完整",
                    "原文摘要": "后续还收费吗",
                    "解释": "客户担心存在额外费用",
                    "confidence": "low",
                    "confidenceReason": "分类依据不足",
                    "reviewStatus": "需人工复核"
                  }
                ]
                """;

        MultiAgentService spyService = org.mockito.Mockito.spy(multiAgentService);
        when(spyService.multiAgentProcess(INFO)).thenReturn(finalResult);

        List<QcRespItem> items = spyService.buildQcRespList(INFO);

        assertEquals(1, items.size());
        QcRespItem item = items.get(0);
        assertEquals("05", item.parentId());
        assertEquals("003", item.sonId());
        assertEquals("不会额外收费，只是套餐说明。", item.message());
        assertEquals("客服解释不够完整", item.explain());
        assertNotNull(item);
    }
}
