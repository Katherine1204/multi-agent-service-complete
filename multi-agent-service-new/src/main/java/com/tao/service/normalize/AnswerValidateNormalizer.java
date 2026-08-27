package com.tao.service.normalize;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.tao.common.CommonTool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class AnswerValidateNormalizer {

    private final ObjectMapper objectMapper;

    public String normalize(String raw) {
        String cleaned = new CommonTool().cleanResult(raw);
        if (cleaned == null || cleaned.isBlank()) {
            return "[]";
        }

        try {
            JsonNode node = objectMapper.readTree(cleaned);
            return normalize(node);
        } catch (Exception e) {
            log.warn("客服回答有效性判断结果解析失败，返回空数组。raw={}", raw, e);
            return "[]";
        }
    }

    public String normalize(JsonNode raw) {
        if (raw == null || raw.isNull()) {
            return "[]";
        }

        try {
            if (raw.isTextual()) {
                return normalize(raw.asText());
            }

            JsonNode source = unwrap(raw);
            if (source == null || source.isNull()) {
                return "[]";
            }
            if (source.isArray()) {
                return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(source);
            }
            if (source.isObject()) {
                ArrayNode arr = objectMapper.createArrayNode();
                arr.add(source);
                return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(arr);
            }
            return "[]";
        } catch (Exception e) {
            log.warn("客服回答有效性判断结果归一化失败，返回空数组", e);
            return "[]";
        }
    }

    private JsonNode unwrap(JsonNode raw) {
        if (!raw.isObject()) {
            return raw;
        }
        if (raw.has("data")) {
            return raw.get("data");
        }
        if (raw.has("result")) {
            return raw.get("result");
        }
        if (raw.has("results")) {
            return raw.get("results");
        }
        if (raw.has("list")) {
            return raw.get("list");
        }
        return raw;
    }
}
