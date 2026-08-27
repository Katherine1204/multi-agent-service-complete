package com.tao.service.normalize;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.common.CommonTool;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.Locale;
import java.util.Set;

@Slf4j
@Component
@RequiredArgsConstructor
public class ProblemClassifyNormalizer {

    private static final String KEY_MAJOR_CODE = "\u95ee\u9898\u5927\u7c7b\u7f16\u53f7";
    private static final String KEY_MAJOR_NAME = "\u95ee\u9898\u5927\u7c7b\u540d\u79f0";
    private static final String KEY_MINOR_CODE = "\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7";
    private static final String KEY_MINOR_NAME = "\u95ee\u9898\u5c0f\u7c7b\u540d\u79f0";
    private static final String KEY_CONFIDENCE = "confidence";
    private static final String KEY_CONFIDENCE_REASON = "confidenceReason";
    private static final String KEY_REVIEW_STATUS = "reviewStatus";
    private static final String CONFIDENCE_LOW = "low";
    private static final String REVIEW_REQUIRED = "\u9700\u4eba\u5de5\u590d\u6838";
    private static final String NEW_CATEGORY = "\u65b0\u5206\u7c7b";
    private static final String DEFAULT_LOW_CONFIDENCE_REASON =
            "分类依据不足或存在歧义，请人工核对分类结果。";
    private static final String INVALID_CONFIDENCE_REASON =
            "模型未提供有效的分类置信度，已按低置信度处理，请人工核对分类结果。";
    private static final String NEW_CATEGORY_CONFIDENCE_REASON =
            "未匹配到现有分类知识，已归入新分类，请人工确认。";
    private static final int MAX_CONFIDENCE_REASON_LENGTH = 300;
    private static final Set<String> ALLOWED_CONFIDENCE = Set.of("high", "medium", CONFIDENCE_LOW);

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
            log.warn("问题分类结果解析失败，返回空数组。raw={}", raw, e);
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
            if (!raw.isArray() && !raw.isObject()) {
                return "[]";
            }
            JsonNode normalized = normalizeRecords(raw);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(normalized);
        } catch (Exception e) {
            log.warn("问题分类结果归一化失败，返回空数组", e);
            return "[]";
        }
    }

    private JsonNode normalizeRecords(JsonNode node) {
        if (node.isArray()) {
            ArrayNode normalized = objectMapper.createArrayNode();
            for (JsonNode item : node) {
                if (item.isObject() && hasClassificationFields((ObjectNode) item)) {
                    ObjectNode record = item.deepCopy();
                    normalizeRecord(record);
                    normalized.add(record);
                }
            }
            return normalized;
        }

        ObjectNode record = (ObjectNode) node.deepCopy();
        if (!hasClassificationFields(record)) {
            return objectMapper.createArrayNode();
        }
        normalizeRecord(record);
        return record;
    }

    private boolean hasClassificationFields(ObjectNode record) {
        return hasText(record, KEY_MAJOR_CODE)
                || hasText(record, KEY_MAJOR_NAME)
                || hasText(record, KEY_MINOR_CODE)
                || hasText(record, KEY_MINOR_NAME);
    }

    private boolean hasText(ObjectNode record, String key) {
        JsonNode value = record.get(key);
        return value != null && !value.isNull() && !value.asText("").trim().isEmpty();
    }

    private void normalizeRecord(ObjectNode record) {
        JsonNode rawConfidence = record.get(KEY_CONFIDENCE);
        boolean validConfidence = isValidConfidence(rawConfidence);
        boolean newCategory = isNewCategory(record);
        String confidence = normalizeConfidence(rawConfidence);
        if (newCategory) {
            confidence = CONFIDENCE_LOW;
        }

        record.put(KEY_CONFIDENCE, confidence);
        record.put(
                KEY_CONFIDENCE_REASON,
                normalizeConfidenceReason(
                        record.path(KEY_CONFIDENCE_REASON).asText(""),
                        confidence,
                        validConfidence,
                        newCategory
                )
        );
        record.put(KEY_REVIEW_STATUS, CONFIDENCE_LOW.equals(confidence) ? REVIEW_REQUIRED : "");
    }

    private boolean isValidConfidence(JsonNode value) {
        if (value == null || !value.isTextual()) {
            return false;
        }
        return ALLOWED_CONFIDENCE.contains(value.asText("").trim().toLowerCase(Locale.ROOT));
    }

    private String normalizeConfidence(JsonNode value) {
        if (!isValidConfidence(value)) {
            return CONFIDENCE_LOW;
        }

        return value.asText("").trim().toLowerCase(Locale.ROOT);
    }

    private String normalizeConfidenceReason(
            String value,
            String confidence,
            boolean validConfidence,
            boolean newCategory) {
        if (!CONFIDENCE_LOW.equals(confidence)) {
            return "";
        }
        if (newCategory) {
            return NEW_CATEGORY_CONFIDENCE_REASON;
        }
        if (!validConfidence) {
            return INVALID_CONFIDENCE_REASON;
        }

        String reason = sanitizeConfidenceReason(value);
        if (!reason.isEmpty()) {
            return reason;
        }
        return DEFAULT_LOW_CONFIDENCE_REASON;
    }

    private String sanitizeConfidenceReason(String value) {
        String reason = value == null ? "" : value.trim().replaceAll("\\s+", " ");
        if (reason.length() <= MAX_CONFIDENCE_REASON_LENGTH) {
            return reason;
        }
        return reason.substring(0, MAX_CONFIDENCE_REASON_LENGTH);
    }

    private boolean isNewCategory(ObjectNode record) {
        return "00".equals(record.path(KEY_MAJOR_CODE).asText("").trim())
                || "000".equals(record.path(KEY_MINOR_CODE).asText("").trim())
                || NEW_CATEGORY.equals(record.path(KEY_MAJOR_NAME).asText("").trim())
                || NEW_CATEGORY.equals(record.path(KEY_MINOR_NAME).asText("").trim());
    }
}
