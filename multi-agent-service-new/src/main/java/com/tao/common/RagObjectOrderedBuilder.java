package com.tao.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Map;

/** 构建严格字段顺序的 rag_object JSON */
public class RagObjectOrderedBuilder {

    private static final ObjectMapper mapper = new ObjectMapper();

    /** 字段顺序必须固定 */
    private static final String[] VALID_ORDERED_KEYS = new String[]{
            "针对的问题",
            "问题大类编号",
            "问题大类名称",
            "问题小类编号",
            "问题小类名称",
            "confidence",
            "confidenceReason",
            "reviewStatus",
            "客服回答",
            "判断回答是否有效",
            "判断原因",
            "原文摘要",
            "解释"
    };

    private static final String[] RES0lVE_ORDERED_KEYS = new String[]{
            "针对的问题",
            "问题大类编号",
            "问题大类名称",
            "问题小类编号",
            "问题小类名称",
            "confidence",
            "confidenceReason",
            "reviewStatus",
            "客服回答",
            "判断回答是否有效",
            "判断原因",
            "判断是否解决问题",
            "解决问题的判断原因",
            "原文摘要",
            "解释"
    };

    /**
     * 构建一个严格字段顺序的  JSON(用于判断客服是否回答有效）
     *
     * @param src 源数据
     * @return 构建的 JSON 字符串
     */
    public static String buildValidOrderedJson(Map<String, Object> src) {
        ObjectNode node = mapper.createObjectNode();

        for (String key : VALID_ORDERED_KEYS) {
            Object v = src.getOrDefault(key, "");
            node.put(key, v == null ? "" : v.toString());
        }

        return node.toString();
    }

    /**
     * 构建一个严格字段顺序的  JSON(用于判断是否解决问题）
     *
     * @param src 源数据
     * @return 构建的 JSON 字符串
     */

    public static String buildResolveOrderedJson(Map<String, Object> src) {
        ObjectNode node = mapper.createObjectNode();

        for (String key : RES0lVE_ORDERED_KEYS) {
            Object v = src.getOrDefault(key, "");
            node.put(key, v == null ? "" : v.toString());
        }

        return node.toString();
    }
}
