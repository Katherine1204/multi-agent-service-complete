package com.tao.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.service.normalize.ProblemExtractNormalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProblemExtractNormalizerTest {

    private final ProblemExtractNormalizer normalizer = new ProblemExtractNormalizer(new ObjectMapper());

    @Test
    void shouldUnwrapObjectListToArray() {
        String raw = """
                {
                  "异议列表": [
                    {
                      "问题": "资费为什么增加",
                      "原文摘要": "客户：为什么后面这些收费呢",
                      "解释": "客户担心后续资费上涨"
                    }
                  ]
                }
                """;

        String result = normalizer.normalize(raw);

        assertTrue(result.contains("\"问题\""));
        assertTrue(result.contains("\"原文摘要\""));
        assertTrue(result.contains("\"解释\""));
    }

    @Test
    void shouldWrapSingleObjectToArray() {
        String raw = """
                {
                  "问题": "是否会额外收费",
                  "原文摘要": "客户：后续是不是要收费",
                  "解释": "客户确认后续资费情况"
                }
                """;

        String result = normalizer.normalize(raw);

        assertTrue(result.trim().startsWith("["));
        assertTrue(result.contains("是否会额外收费"));
    }

    @Test
    void shouldReturnEmptyArrayForInvalidJson() {
        assertEquals("[]", normalizer.normalize("not-json"));
    }
}
