package com.tao.service.normalize;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.common.CommonTool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProblemExtractNormalizer {

    private static final String KEY_LIST = "异议列表";
    private static final String KEY_PROBLEM = "问题";
    private static final String KEY_RAW_SUMMARY = "原文摘要";
    private static final String KEY_EXPLAIN = "解释";

    private final ObjectMapper objectMapper;

    public String normalize(String raw) {
        String cleaned = new CommonTool().cleanResult(raw);
        if (cleaned == null || cleaned.isBlank()) {
            return "[]";
        }
        try {
            JsonNode root = objectMapper.readTree(cleaned);
            return normalize(root);
        } catch (Exception e) {
            log.warn("问题抽取结果解析失败，返回空数组。raw={}", raw, e);
            return "[]";
        }
    }

    public String normalize(JsonNode root) {
        if (root == null || root.isNull()) {
            return "[]";
        }
        if (root.isTextual()) {
            return normalize(root.asText());
        }
        try {
            JsonNode source = unwrap(root);
            ArrayNode normalized = objectMapper.createArrayNode();

            if (source.isArray()) {
                for (JsonNode item : source) {
                    ObjectNode problemNode = normalizeItem(item);
                    if (problemNode != null) {
                        normalized.add(problemNode);
                    }
                }
            } else if (source.isObject()) {
                ObjectNode problemNode = normalizeItem(source);
                if (problemNode != null) {
                    normalized.add(problemNode);
                }
            }

            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(normalized);
        } catch (Exception e) {
            log.warn("问题抽取结果归一化失败，返回空数组", e);
            return "[]";
        }
    }

    private JsonNode unwrap(JsonNode root) {
        if (root.isObject() && root.has(KEY_LIST)) {
            return root.get(KEY_LIST);
        }
        return root;
    }

    private ObjectNode normalizeItem(JsonNode item) {
        if (item == null || !item.isObject()) {
            return null;
        }
        ObjectNode normalized = objectMapper.createObjectNode();
        normalized.put(KEY_PROBLEM, firstNonBlank(item,
                KEY_PROBLEM, "问题内容", "提出的问题", "针对的问题"));
        normalized.put(KEY_RAW_SUMMARY, firstNonBlank(item,
                KEY_RAW_SUMMARY, "原文摘要内容", "摘要", "原文"));
        normalized.put(KEY_EXPLAIN, firstNonBlank(item,
                KEY_EXPLAIN, "解读", "分析", "说明"));
        if (normalized.get(KEY_PROBLEM).asText().isBlank()
                && normalized.get(KEY_RAW_SUMMARY).asText().isBlank()
                && normalized.get(KEY_EXPLAIN).asText().isBlank()) {
            return null;
        }
        return normalized;
    }

    private String firstNonBlank(JsonNode node, String... keys) {
        for (String key : keys) {
            JsonNode value = node.get(key);
            if (value != null && !value.isNull()) {
                String text = value.asText("").trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return "";
    }
}
