package com.tao.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.service.normalize.AnswerValidateNormalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AnswerValidateNormalizerTest {

    private static final String KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898";
    private static final String KEY_VALID = "\u5224\u65ad\u56de\u7b54\u662f\u5426\u6709\u6548";
    private static final String KEY_VALID_REASON = "\u5224\u65ad\u539f\u56e0";

    private final AnswerValidateNormalizer normalizer = new AnswerValidateNormalizer(new ObjectMapper());

    @Test
    void shouldUnwrapDataArrayToArray() {
        String raw = """
                {
                  "data": [
                    {
                      "\u9488\u5bf9\u7684\u95ee\u9898": "\u54a8\u8be2\u591a\u6263\u8d39\u539f\u56e0",
                      "\u5224\u65ad\u56de\u7b54\u662f\u5426\u6709\u6548": "\u662f",
                      "\u5224\u65ad\u539f\u56e0": "\u56de\u7b54\u76f4\u63a5\u89e3\u91ca\u4e86\u6263\u8d39\u6765\u6e90\u5e76\u7ed9\u51fa\u5904\u7406\u65b9\u5f0f"
                    }
                  ]
                }
                """;

        String result = normalizer.normalize(raw);

        assertTrue(result.trim().startsWith("["));
        assertTrue(result.contains("\"" + KEY_TARGET_PROBLEM + "\""));
        assertTrue(result.contains("\"" + KEY_VALID + "\""));
        assertTrue(result.contains("\"" + KEY_VALID_REASON + "\""));
    }

    @Test
    void shouldWrapSingleObjectToArray() {
        String raw = """
                {
                  "\u9488\u5bf9\u7684\u95ee\u9898": "\u54a8\u8be2\u5957\u9910\u662f\u5426\u53ef\u4ee5\u53d6\u6d88",
                  "\u5224\u65ad\u56de\u7b54\u662f\u5426\u6709\u6548": "\u5426",
                  "\u5224\u65ad\u539f\u56e0": "\u56de\u7b54\u53ea\u6709\u6557\u8853\u6ca1\u6709\u89e3\u7b54\u95ee\u9898"
                }
                """;

        String result = normalizer.normalize(raw);

        assertTrue(result.trim().startsWith("["));
        assertTrue(result.contains("\u54a8\u8be2\u5957\u9910\u662f\u5426\u53ef\u4ee5\u53d6\u6d88"));
    }

    @Test
    void shouldReturnEmptyArrayForInvalidJson() {
        assertEquals("[]", normalizer.normalize("not-json"));
    }
}
