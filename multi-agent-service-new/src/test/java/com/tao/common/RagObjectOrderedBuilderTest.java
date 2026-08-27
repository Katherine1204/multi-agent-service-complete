package com.tao.common;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RagObjectOrderedBuilderTest {

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldPersistConfidenceReasonInValidAndResolvedRagObjects() throws Exception {
        Map<String, Object> source = Map.of(
                "针对的问题", "是否额外收费",
                "confidence", "low",
                "confidenceReason", "存在多个相近分类候选",
                "reviewStatus", "需人工复核"
        );

        assertMetadata(RagObjectOrderedBuilder.buildValidOrderedJson(source));
        assertMetadata(RagObjectOrderedBuilder.buildResolveOrderedJson(source));
    }

    private void assertMetadata(String json) throws Exception {
        JsonNode result = objectMapper.readTree(json);

        assertEquals("low", result.path("confidence").asText());
        assertEquals("存在多个相近分类候选", result.path("confidenceReason").asText());
        assertEquals("需人工复核", result.path("reviewStatus").asText());
        assertTrue(json.indexOf("\"confidence\"") < json.indexOf("\"confidenceReason\""));
        assertTrue(json.indexOf("\"confidenceReason\"") < json.indexOf("\"reviewStatus\""));
    }
}
