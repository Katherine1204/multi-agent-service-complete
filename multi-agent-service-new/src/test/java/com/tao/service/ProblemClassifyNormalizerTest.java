package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.service.normalize.ProblemClassifyNormalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProblemClassifyNormalizerTest {

    private static final String KEY_TARGET_PROBLEM = "针对的问题";
    private static final String KEY_MAJOR_CODE = "问题大类编号";
    private static final String KEY_MINOR_CODE = "问题小类编号";
    private static final String KEY_CONFIDENCE = "confidence";
    private static final String KEY_CONFIDENCE_REASON = "confidenceReason";
    private static final String KEY_REVIEW_STATUS = "reviewStatus";
    private static final String REVIEW_REQUIRED = "需人工复核";
    private static final String DEFAULT_LOW_CONFIDENCE_REASON =
            "分类依据不足或存在歧义，请人工核对分类结果。";
    private static final String INVALID_CONFIDENCE_REASON =
            "模型未提供有效的分类置信度，已按低置信度处理，请人工核对分类结果。";
    private static final String NEW_CATEGORY_CONFIDENCE_REASON =
            "未匹配到现有分类知识，已归入新分类，请人工确认。";

    private final ObjectMapper objectMapper = new ObjectMapper();
    private final ProblemClassifyNormalizer normalizer =
            new ProblemClassifyNormalizer(objectMapper);

    @Test
    void shouldNormalizeConfidenceAndReviewStatusForEveryArrayRecord() throws Exception {
        String raw = """
                [
                  {
                    "针对的问题": "low",
                    "问题大类编号": "01",
                    "问题小类编号": "001",
                    "confidence": " LOW ",
                    "confidenceReason": "  存在多个\\n相近分类候选  ",
                    "reviewStatus": ""
                  },
                  {
                    "针对的问题": "high",
                    "问题大类编号": "01",
                    "问题小类编号": "002",
                    "confidence": " High ",
                    "confidenceReason": "不应保留的旧原因",
                    "reviewStatus": "需人工复核"
                  },
                  {
                    "针对的问题": "medium",
                    "问题大类编号": "01",
                    "问题小类编号": "003",
                    "confidence": "MEDIUM",
                    "confidenceReason": "中置信度不应保留原因"
                  },
                  {
                    "针对的问题": "invalid",
                    "问题大类编号": "01",
                    "问题小类编号": "004",
                    "confidence": "unknown",
                    "confidenceReason": "命中明确"
                  },
                  {
                    "针对的问题": "missing",
                    "问题大类编号": "01",
                    "问题小类编号": "005"
                  },
                  {
                    "针对的问题": "low-missing-reason",
                    "问题大类编号": "01",
                    "问题小类编号": "009",
                    "confidence": "low"
                  },
                  {
                    "针对的问题": "new-major",
                    "问题大类编号": "00",
                    "问题小类编号": "006",
                    "confidence": "high",
                    "confidenceReason": "命中明确且唯一"
                  },
                  {
                    "针对的问题": "new-minor",
                    "问题大类编号": "01",
                    "问题小类编号": "000",
                    "confidence": "medium"
                  },
                  {
                    "针对的问题": "new-major-name",
                    "问题大类编号": "01",
                    "问题大类名称": "新分类",
                    "问题小类编号": "007",
                    "confidence": "high"
                  },
                  {
                    "针对的问题": "new-minor-name",
                    "问题大类编号": "01",
                    "问题小类编号": "008",
                    "问题小类名称": "新分类",
                    "confidence": "high"
                  }
                ]
                """;

        JsonNode result = objectMapper.readTree(normalizer.normalize(raw));

        assertEquals(10, result.size());
        assertRecord(result.get(0), "low", "low", "存在多个 相近分类候选", REVIEW_REQUIRED);
        assertRecord(result.get(1), "high", "high", "", "");
        assertRecord(result.get(2), "medium", "medium", "", "");
        assertRecord(result.get(3), "invalid", "low", INVALID_CONFIDENCE_REASON, REVIEW_REQUIRED);
        assertRecord(result.get(4), "missing", "low", INVALID_CONFIDENCE_REASON, REVIEW_REQUIRED);
        assertRecord(result.get(5), "low-missing-reason", "low",
                DEFAULT_LOW_CONFIDENCE_REASON, REVIEW_REQUIRED);
        assertRecord(result.get(6), "new-major", "low",
                NEW_CATEGORY_CONFIDENCE_REASON, REVIEW_REQUIRED);
        assertRecord(result.get(7), "new-minor", "low",
                NEW_CATEGORY_CONFIDENCE_REASON, REVIEW_REQUIRED);
        assertRecord(result.get(8), "new-major-name", "low",
                NEW_CATEGORY_CONFIDENCE_REASON, REVIEW_REQUIRED);
        assertRecord(result.get(9), "new-minor-name", "low",
                NEW_CATEGORY_CONFIDENCE_REASON, REVIEW_REQUIRED);
    }

    @Test
    void shouldNormalizeSingleObjectAndTreatNullConfidenceAsLow() throws Exception {
        JsonNode raw = objectMapper.readTree("""
                {
                  "针对的问题": "null-confidence",
                  "问题大类编号": "02",
                  "问题小类编号": "001",
                  "confidence": null,
                  "原文摘要": "保留的摘要"
                }
                """);

        JsonNode result = objectMapper.readTree(normalizer.normalize(raw));

        assertTrue(result.isObject());
        assertRecord(result, "null-confidence", "low", INVALID_CONFIDENCE_REASON, REVIEW_REQUIRED);
        assertEquals("保留的摘要", result.path("原文摘要").asText());
    }

    @Test
    void shouldLimitLowConfidenceReasonLength() throws Exception {
        var raw = objectMapper.createObjectNode();
        raw.put(KEY_TARGET_PROBLEM, "long-reason");
        raw.put(KEY_MAJOR_CODE, "02");
        raw.put(KEY_MINOR_CODE, "002");
        raw.put(KEY_CONFIDENCE, "low");
        raw.put(KEY_CONFIDENCE_REASON, "x".repeat(320));

        JsonNode result = objectMapper.readTree(normalizer.normalize(raw));

        assertEquals(300, result.path(KEY_CONFIDENCE_REASON).asText().length());
        assertEquals(REVIEW_REQUIRED, result.path(KEY_REVIEW_STATUS).asText());
    }

    @Test
    void shouldDiscardEmptySingleObjectInsteadOfCreatingManualReviewRecord() throws Exception {
        JsonNode emptyObject = objectMapper.readTree(normalizer.normalize("{}"));
        JsonNode confidenceOnly = objectMapper.readTree(
                normalizer.normalize("""
                        {
                          "confidence": "low",
                          "confidenceReason": "依据不足"
                        }
                        """)
        );

        assertTrue(emptyObject.isArray());
        assertTrue(emptyObject.isEmpty());
        assertTrue(confidenceOnly.isArray());
        assertTrue(confidenceOnly.isEmpty());
    }

    @Test
    void shouldFilterInvalidArrayItemsAndKeepValidRecord() throws Exception {
        JsonNode result = objectMapper.readTree(normalizer.normalize("""
                [
                  {},
                  "noise",
                  null,
                  {"confidence": "low"},
                  {
                    "针对的问题": "valid",
                    "问题大类编号": "02",
                    "问题小类编号": "003",
                    "confidence": "high"
                  }
                ]
                """));

        assertTrue(result.isArray());
        assertEquals(1, result.size());
        assertRecord(result.get(0), "valid", "high", "", "");
    }

    private void assertRecord(
            JsonNode record,
            String expectedProblem,
            String expectedConfidence,
            String expectedConfidenceReason,
            String expectedReviewStatus) {
        assertAll(
                () -> assertEquals(expectedProblem, record.path(KEY_TARGET_PROBLEM).asText()),
                () -> assertEquals(expectedConfidence, record.path(KEY_CONFIDENCE).asText()),
                () -> assertTrue(record.has(KEY_CONFIDENCE_REASON),
                        "Every normalized record should expose confidenceReason"),
                () -> assertEquals(
                        expectedConfidenceReason,
                        record.path(KEY_CONFIDENCE_REASON).asText()
                ),
                () -> assertTrue(record.has(KEY_REVIEW_STATUS),
                        "Every normalized record should expose reviewStatus"),
                () -> assertEquals(expectedReviewStatus, record.path(KEY_REVIEW_STATUS).asText()),
                () -> assertTrue(record.has(KEY_MAJOR_CODE)),
                () -> assertTrue(record.has(KEY_MINOR_CODE))
        );
    }
}
