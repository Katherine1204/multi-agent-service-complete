/*
package com.tao.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.function.BiFunction;

*/
/**
 * 客户异议“问题分类”工具
 * 之前的处理逻辑：多条问题 + 一次检索 + 一次回答，query 过长、语料搅在一起，回复会变形
 * 现在按单个问题流式调用外部传入的分类函数，并合并结果
 *//*

@Slf4j
@Component
public class ProblemClassifyTool extends BaseTool {

    */
/**
     * 对多个已抽取的客户问题进行分类。
     *
     * @param info             客服与客户的对话文本
     * @param problemsJson     已抽取好的问题列表 JSON 字符串：
     *                         [
     *                           {"问题": "...", "原文摘要": "...", "解释": "..."},
     *                           {"问题": "...", "原文摘要": "...", "解释": "..."}
     *                         ]
     * @param singleClassifier 单问题分类函数，由 ServiceApp 提供：
     *                         (info, oneProblemJson) -> 单问题 RAG 输出 JSON 字符串
     * @return JSON 数组字符串：
     *         [
     *           {"针对的问题": "...", "问题大类编号": "...", ...},
     *           {"针对的问题": "...", "问题大类编号": "...", ...}
     *         ]
     *//*

    public String doClassify(String info,
                             String problemsJson,
                             BiFunction<String, String, String> singleClassifier) {
        if (problemsJson == null || problemsJson.isBlank()) {
            log.warn("问题列表problems为空");
            return "[]";
        }

        try {
            String cleanedProblems = cleanResult(problemsJson);
            if (cleanedProblems == null) {
                log.warn("问题列表problems为空或不是JSON");
                return "[]";
            }

            JsonNode root = objectMapper.readTree(cleanedProblems);

            // 如果不是数组，当作“单个问题”处理
            if (!root.isArray()) {
                String oneResultRaw = singleClassifier.apply(info, cleanedProblems);
                String oneResult = cleanResult(oneResultRaw);
                if (oneResult == null || oneResult.isBlank()) {
                    return "[]";
                }
                // wq: 非数组分支也按美化后的 JSON 返回，保持一致的可读性
                String prettySingle = toPrettyOrNull(oneResult);
                return prettySingle == null ? "[]" : prettySingle;
            }

            ArrayNode problemArray = (ArrayNode) root;
            ArrayNode resultArray = objectMapper.createArrayNode();

            for (JsonNode item : problemArray) {
                String oneProblemJson = objectMapper.writeValueAsString(item);
                log.debug("开始对单个问题做 RAG 分类: {}", oneProblemJson);

                String oneResultRaw = singleClassifier.apply(info, oneProblemJson);
                String oneResult = cleanResult(oneResultRaw);
                if (oneResult == null || oneResult.isBlank()) {
                    log.warn("单问题分类返回空或非JSON，跳过。问题: {}", oneProblemJson);
                    continue;
                }

                try {
                    JsonNode parsed = objectMapper.readTree(oneResult);
                    if (parsed.isArray()) {
                        for (JsonNode node : parsed) {
                            resultArray.add(node);
                        }
                    } else if (!parsed.isNull()) {
                        resultArray.add(parsed);
                    }
                } catch (Exception e) {
                    log.warn("解析单问题分类结果失败，跳过该条。原始结果: {}", oneResult, e);
                }
            }

            // wq: 统一使用 pretty printer 输出，终端/日志更易读
            String finalResult = objectMapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsString(resultArray);
            log.info("RAG 分类最终合并结果: {}", finalResult);
            return finalResult;

        } catch (Exception e) {
            log.error("doClassify 解析 problemsJson 失败，直接返回空数组", e);
            return "[]";
        }
    }
}*/
