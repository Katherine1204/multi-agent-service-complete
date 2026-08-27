package com.tao.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

/**
 * 工具类基类，包含所有工具类共享的方法和属性
 */
@Slf4j
public abstract class BaseTool {

    protected final ObjectMapper objectMapper;

    /**
     * 构造函数，初始化ObjectMapper
     */
    protected BaseTool() {
        this.objectMapper = new ObjectMapper();
    }

    /**
     * 清理模型输出：去掉 ``` 包裹、XML/HTML 标签，并截断到首个 { 或 [
     *
     * @param raw 原始模型输出
     * @return 清理后的JSON字符串，或null如果无法解析
     */
    protected String cleanResult(String raw) {
        if (raw == null) {
            return null;
        }
        String cleaned = raw.trim();
        
        // 去掉 ``` 包裹
        if (cleaned.startsWith("```")) {
            int firstLineBreak = cleaned.indexOf('\n');
            if (firstLineBreak > 0) {
                cleaned = cleaned.substring(firstLineBreak + 1);
            }
            if (cleaned.endsWith("```")) {
                cleaned = cleaned.substring(0, cleaned.length() - 3);
            }
            cleaned = cleaned.trim();
        }
        
        // 去掉 <...> 标签（如 <think>、HTML 等）
        if (cleaned.contains("<") && cleaned.contains(">")) {
            cleaned = cleaned.replaceAll("<[^>]+>", "").trim();
        }
        
        // 只保留从第一个 { 或 [ 开始的部分
        int brace = cleaned.indexOf('{');
        int bracket = cleaned.indexOf('[');
        int start = -1;
        if (brace >= 0 && bracket >= 0) {
            start = Math.min(brace, bracket);
        } else if (brace >= 0) {
            start = brace;
        } else if (bracket >= 0) {
            start = bracket;
        }
        
        if (start >= 0) {
            cleaned = cleaned.substring(start).trim();
        } else {
            return null;
        }
        
        // 非 JSON 开头直接判空
        if (!(cleaned.startsWith("{") || cleaned.startsWith("["))) {
            return null;
        }
        
        return cleaned;
    }

    /**
     * 将合法 JSON 转成缩进格式，便于终端阅读；异常时返回 null 走兜底
     *
     * @param json 原始JSON字符串
     * @return 美化后的JSON字符串，或null如果无法解析
     */
    protected String toPrettyOrNull(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(json);
            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(node);
        } catch (Exception e) {
            return null;
        }
    }
}