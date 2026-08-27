package com.tao.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.service.normalize.ProblemResolveNormalizer;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProblemResolveNormalizerTest {

    private static final String KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898";
    private static final String KEY_RESOLVED = "\u5224\u65ad\u662f\u5426\u89e3\u51b3\u95ee\u9898";
    private static final String KEY_RESOLVED_REASON = "\u89e3\u51b3\u95ee\u9898\u7684\u5224\u65ad\u539f\u56e0";

    private final ProblemResolveNormalizer normalizer = new ProblemResolveNormalizer(new ObjectMapper());

    @Test
    void shouldUnwrapResultArrayToArray() {
        String raw = """
                {
                  "result": [
                    {
                      "\u9488\u5bf9\u7684\u95ee\u9898": "\u54a8\u8be2\u591a\u6263\u8d39\u539f\u56e0",
                      "\u5224\u65ad\u662f\u5426\u89e3\u51b3\u95ee\u9898": "\u662f",
                      "\u89e3\u51b3\u95ee\u9898\u7684\u5224\u65ad\u539f\u56e0": "\u5ba2\u670d\u7ed9\u51fa\u4e86\u76f4\u63a5\u53ef\u6267\u884c\u7684\u53d6\u6d88\u65b9\u5f0f"
                    }
                  ]
                }
                """;

        String result = normalizer.normalize(raw);

        assertTrue(result.trim().startsWith("["));
        assertTrue(result.contains("\"" + KEY_TARGET_PROBLEM + "\""));
        assertTrue(result.contains("\"" + KEY_RESOLVED + "\""));
        assertTrue(result.contains("\"" + KEY_RESOLVED_REASON + "\""));
    }

    @Test
    void shouldWrapSingleObjectToArray() {
        String raw = """
                {
                  "\u9488\u5bf9\u7684\u95ee\u9898": "\u8be2\u95ee\u80fd\u5426\u8f6c\u62108\u5143\u5957\u9910",
                  "\u5224\u65ad\u662f\u5426\u89e3\u51b3\u95ee\u9898": "\u5426",
                  "\u89e3\u51b3\u95ee\u9898\u7684\u5224\u65ad\u539f\u56e0": "\u5ba2\u670d\u53ea\u662f\u8bb0\u5f55\u8bc9\u6c42\uff0c\u6ca1\u6709\u5f53\u573a\u5b8c\u6210\u529e\u7406"
                }
                """;

        String result = normalizer.normalize(raw);

        assertTrue(result.trim().startsWith("["));
        assertTrue(result.contains("\u8be2\u95ee\u80fd\u5426\u8f6c\u62108\u5143\u5957\u9910"));
    }

    @Test
    void shouldReturnEmptyArrayForInvalidJson() {
        assertEquals("[]", normalizer.normalize("not-json"));
    }
}
