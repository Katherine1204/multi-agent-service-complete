package com.tao.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.agent.SingleProblemClassifyWithRagAgent;
import com.tao.common.CommonTool;
import com.tao.common.RagObjectOrderedBuilder;
import com.tao.dto.QcRespItem;
import com.tao.service.api.AnswerValidator;
import com.tao.service.api.ProblemClassifier;
import com.tao.service.api.ProblemExtractor;
import com.tao.service.api.ProblemResolver;
import jakarta.annotation.Resource;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

@Slf4j
@Service
@RequiredArgsConstructor
public class MultiAgentService {
    @Resource
    private SingleProblemClassifyWithRagAgent singleProblemClassifyWithRagAgent;
    private final AnswerValidator answerValidator;
    private final ProblemExtractor problemExtractor;
    private final ProblemClassifier problemClassifier;
    private final ProblemResolver problemResolver;

    protected final ObjectMapper objectMapper;
    private final JdbcTemplate jdbcTemplate;

    private static final String KEY_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898";//针对的问题
    private static final String KEY_MAJOR_CODE = "\u95ee\u9898\u5927\u7c7b\u7f16\u53f7";//问题大类编码
    private static final String KEY_MAJOR_NAME = "\u95ee\u9898\u5927\u7c7b\u540d\u79f0";//问题大类名称
    private static final String KEY_MINOR_CODE = "\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7";//问题小类编码
    private static final String KEY_MINOR_NAME = "\u95ee\u9898\u5c0f\u7c7b\u540d\u79f0";//问题小类名称
    private static final String KEY_ANSWER = "\u5ba2\u670d\u56de\u7b54";//客服回答
    private static final String KEY_VALID = "\u5224\u65ad\u56de\u7b54\u662f\u5426\u6709\u6548";//判断回答是否有效
    private static final String KEY_VALID_REASON = "\u5224\u65ad\u539f\u56e0";//判断原因
    private static final String KEY_RESOLVED = "\u5224\u65ad\u662f\u5426\u89e3\u51b3\u95ee\u9898";//判断是否解决问题
    private static final String KEY_RESOLVED_REASON = "\u89e3\u51b3\u95ee\u9898\u7684\u5224\u65ad\u539f\u56e0";//解决问题的判断原因
    private static final String KEY_RAW_SUMMARY = "\u539f\u6587\u6458\u8981";//原始问题摘要
    private static final String KEY_EXPLAIN = "\u89e3\u91ca";//问题解释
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
    private static final String UNMATCHED_METADATA_CONFIDENCE_REASON =
            "无法可靠关联原始分类置信度信息，请人工核对分类结果。";
    private static final int MAX_CONFIDENCE_REASON_LENGTH = 300;
    private static final Set<String> ALLOWED_CONFIDENCE = Set.of("high", "medium", CONFIDENCE_LOW);

    private record ClassificationMetadata(String confidence, String confidenceReason) {
    }

    /**
     * 多智能体处理主流程
     * 1. 从对话中提取客户问题
     * 2. 基于 RAG 对问题进行分类
     * 3. 判断客服回答是否有效
     * 4. 对有效回答进一步判断是否解决问题
     * 5. 根据判断结果存入相应案例库
     */
    public String multiAgentProcess(String info) {
        try {
            // 1.对对话进行问题抽取
            String problemExactJson = problemExtractor.extract(info);
            // 对得到的模型原始输出进行清洗
            problemExactJson = new CommonTool().cleanResult(problemExactJson);
            log.info("对问题提取Agent输出清洗后得到的 problem: {}", problemExactJson);
            if (problemExactJson == null || problemExactJson.isBlank() || "[]".equals(problemExactJson.trim())) {
                log.warn("问题列表problems为空");
                return "";
            }

            // 2.基于 RAG 对问题进行分类
            String ragClassifyResult = problemClassifier.classify(info, problemExactJson);
            log.info("所有问题基于 RAG 分类后合并的结果: {}", ragClassifyResult);
            if (ragClassifyResult == null || ragClassifyResult.isBlank() || ragClassifyResult.equals("[]")) {
                log.warn("RAG 输出为空 → 自动记录失败案例");
                insertFailedCase(info, "{}", null, null, "RAG分类结果为空");
                return "";
            }

            // 3.判断客服的回答是否有效
            // (1) 获取加入了客服回答是否有效判断的ragJson
            String validatorJson = answerValidator.validate(info, ragClassifyResult);
            if (validatorJson == null || validatorJson.isBlank() || "[]".equals(validatorJson.trim())) {
                log.warn("answer validation result is empty");
                insertFailedCase(info, ragClassifyResult, null, null, "answer validation result is empty");
                return "";
            }
            validatorJson = restoreClassificationMetadata(ragClassifyResult, validatorJson);
            log.info("判断客服是否回答有效后的最终输出: {}", validatorJson);
            List<Map<String, Object>> finalResult = new ArrayList<>();//用来存储最终的所有问题对象
            List<Map<String, Object>> validAnswers = new ArrayList<>();//用来存储有效的回答问题对象

            // 处理无效回答，存入失败案例库
            List<Map<String, Object>> validatorList =
                    objectMapper.readValue(validatorJson, new TypeReference<>() {});
            for (Map<String, Object> obj : validatorList) {
                Map<String, Object> normalized = normalizeMap(obj);
                String valid = (String) normalized.getOrDefault(KEY_VALID, "");

                if ("否".equals(valid)) {
                    finalResult.add(normalized);
                    // 无效回答直接存入失败案例表
                    String orderedRagObjectJson = RagObjectOrderedBuilder.buildValidOrderedJson(normalized);
                    insertFailedCase(
                            info,
                            orderedRagObjectJson,
                            (String) normalized.get(KEY_PROBLEM),
                            (String) normalized.get(KEY_ANSWER),
                            (String) normalized.get(KEY_VALID_REASON)
                    );
                } else if ("是".equals(valid)) {
                    // 存储有效回答，用于继续判断该回答是否解决了用户问题
                    validAnswers.add(normalized);
                }
            }

            // 4.判断有效回答是否解决了问题

            if (validAnswers.isEmpty()) {
                log.info("没有有效的客服回答，结束处理");
                return objectMapper.writeValueAsString(finalResult);
            }

            // 将有效回答转为 JSON 字符串
            String validAnswersJson = objectMapper.writeValueAsString(validAnswers);

            // 调用 ProblemResolver 批量判断是否解决问题
            String resolvedResultJson = problemResolver.resolve(info, validAnswersJson);
            resolvedResultJson = restoreClassificationMetadata(validAnswersJson, resolvedResultJson);
            log.info("问题是否解决的最终判断结果: {}", resolvedResultJson);

            // 解析判断结果
            JsonNode resultArray = objectMapper.readTree(resolvedResultJson);
            if (!resultArray.isArray() || resultArray.size() == 0) {
                log.warn("问题解决性判断结果为空");
                return objectMapper.writeValueAsString(finalResult);
            }

            // 遍历结果，根据是否解决问题存入不同的表
            for (JsonNode obj : resultArray) {
                // 将 JsonNode 转换为 Map<String, Object>
                Map<String, Object> objMap = objectMapper.treeToValue(obj, new TypeReference<>() {});
                Map<String, Object> normalized = normalizeMap(objMap);
                finalResult.add(normalized);
                // 构建有序 JSON
                String orderedJson = RagObjectOrderedBuilder.buildResolveOrderedJson(normalized);

                String resolved = getStringValue(normalized, KEY_RESOLVED);
                String resolvedReason = getStringValue(normalized, KEY_RESOLVED_REASON);

                if ("是".equals(resolved)) {
                    // 解决了问题 → 存入成功案例表
                    insertSuccessCase(
                            info,
                            orderedJson,
                            getStringValue(normalized, KEY_PROBLEM),
                            getStringValue(normalized, KEY_ANSWER),
                            resolvedReason
                    );
                } else {
                    // 未解决问题 → 存入失败案例表
                    insertFailedCase(
                            info,
                            orderedJson,
                            getStringValue(normalized, KEY_PROBLEM),
                            getStringValue(normalized, KEY_ANSWER),
                            resolvedReason
                    );
                }
            }
            //统一使用 pretty printer 输出，终端/日志更易读
            String finalResultJson = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(finalResult);
            log.info("最终处理结果: {}", finalResultJson);
            return finalResultJson;
        } catch (JsonProcessingException ex) {
            throw new RuntimeException(ex);
        }
    }



    /**
     * 对已抽取的客户问题基于RAG进行分类。
     * @param info 客服与客户的对话文本
     * @param problemExactJson 已抽取好的问题列表 JSON 字符串
     * @return JSON 数组字符串，包含分类结果
     */
    public String problemClassifyWithRag(String info, String problemExactJson) {
        try {
            CommonTool commonTool = new CommonTool();
            String cleanedProblems = commonTool.cleanResult(problemExactJson);
            if (cleanedProblems == null) {
                log.warn("问题列表problems为空或不是JSON");
                return "[]";
            }
            JsonNode root = objectMapper.readTree(cleanedProblems);

            // 如果不是数组，当作“单个问题”处理
            if (!root.isArray()) {
                String oneResultRaw = singleProblemClassifyWithRagAgent.classifySingleProblemWithRag(info, cleanedProblems);
                log.info("单个问题分类Agent输出结果: {}", oneResultRaw);
                String oneResult = commonTool.cleanResult(oneResultRaw);
                if (oneResult == null || oneResult.isBlank()) {
                    return "[]";
                }
                // wq: 非数组分支也按美化后的 JSON 返回，保持一致的可读性
                String prettySingle = commonTool.toPrettyOrNull(oneResult);
                return prettySingle == null ? "[]" : prettySingle;
            }
            // 如果是数组，循环取出“单个问题”处理
            ArrayNode problemArray = (ArrayNode) root;
            ArrayNode resultArray = objectMapper.createArrayNode();

            for (JsonNode item : problemArray) {
                String oneProblemJson = objectMapper.writeValueAsString(item);
                log.info("开始对单个问题做 RAG 分类: {}", oneProblemJson);

                String oneResultRaw = singleProblemClassifyWithRagAgent.classifySingleProblemWithRag(info, oneProblemJson);
                String oneResult = commonTool.cleanResult(oneResultRaw);
                log.info("对单个问题分类Agent原输出清洗后的结果: {}", oneResult);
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
            return finalResult;
        } catch (Exception e) {
            log.error("problemClassifyWithRag 解析 problemExactJson 失败，直接返回空数组", e);
            return "[]";
        }
    }

    public List<QcRespItem> buildQcRespList(String info) {
        try {
            List<Map<String, Object>> resultList = buildQcResultList(info);
            if (resultList.isEmpty()) {
                return List.of();
            }
            List<QcRespItem> items = new ArrayList<>();
            for (Map<String, Object> normalized : resultList) {
                String parentId = getStringValue(normalized, KEY_MAJOR_CODE);
                String sonId = getStringValue(normalized, KEY_MINOR_CODE);
                String message = firstNonBlank(
                        getStringValue(normalized, KEY_ANSWER),
                        getStringValue(normalized, KEY_RAW_SUMMARY),
                        getStringValue(normalized, KEY_PROBLEM)
                );
                String explain = firstNonBlank(
                        getStringValue(normalized, KEY_RESOLVED_REASON),
                        getStringValue(normalized, KEY_VALID_REASON),
                        getStringValue(normalized, KEY_EXPLAIN)
                );
                items.add(new QcRespItem(parentId, sonId, message, explain));
            }
            return items;
        } catch (Exception e) {
            log.error("构建 QC 回调列表失败", e);
            return List.of();
        }
    }

    public List<Map<String, Object>> buildQcResultList(String info) {
        try {
            String finalResultJson = multiAgentProcess(info);
            log.info("multiAgentProcess 处理结果: {}", finalResultJson);
            if (finalResultJson == null || finalResultJson.isBlank()) {
                return List.of();
            }
            JsonNode finalResult = objectMapper.readTree(finalResultJson);
            if (!finalResult.isArray()) {
                log.warn("最终处理结果不是数组，直接返回空列表");
                return List.of();
            }
            List<Map<String, Object>> items = new ArrayList<>();
            for (JsonNode node : finalResult) {
                Map<String, Object> raw = objectMapper.convertValue(node, new TypeReference<Map<String, Object>>() {});
                items.add(normalizeMap(raw));
            }
            return items;
        } catch (Exception e) {
            log.error("构建 QC 回调结果失败", e);
            return List.of();
        }
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }

    private Map<String, Object> normalizeMap(Map<String, Object> src) {
        Map<String, Object> normalized = new LinkedHashMap<>();
        normalized.put(KEY_PROBLEM, firstNonBlankValue(src,
                KEY_PROBLEM,  "问题内容", "提出的问题"));
        normalized.put(KEY_MAJOR_CODE, firstNonBlankValue(src,
                KEY_MAJOR_CODE, "问题大类", "父级编号"));
        normalized.put(KEY_MAJOR_NAME, firstNonBlankValue(src,
                KEY_MAJOR_NAME, "问题大类名"));
        normalized.put(KEY_MINOR_CODE, firstNonBlankValue(src,
                KEY_MINOR_CODE, "问题小类", "子级编号"));
        normalized.put(KEY_MINOR_NAME, firstNonBlankValue(src,
                KEY_MINOR_NAME, "问题小类名"));
        normalized.put(KEY_ANSWER, firstNonBlankValue(src,
                KEY_ANSWER, "客服回复", "客服答复"));
        normalized.put(KEY_VALID, firstNonBlankValue(src,
                KEY_VALID, "判断回复是否有效"));
        normalized.put(KEY_VALID_REASON, firstNonBlankValue(src,
                KEY_VALID_REASON, "客服回答有效性判断理由"));
        normalized.put(KEY_RESOLVED, firstNonBlankValue(src,
                KEY_RESOLVED, "是否解决问题"));
        normalized.put(KEY_RESOLVED_REASON, firstNonBlankValue(src,
                KEY_RESOLVED_REASON, "解决原因"));
        normalized.put(KEY_RAW_SUMMARY, firstNonBlankValue(src,
                KEY_RAW_SUMMARY, "原文摘要内容"));
        normalized.put(KEY_EXPLAIN, firstNonBlankValue(src,
                KEY_EXPLAIN, "解读", "分析"));
        String rawConfidence = firstNonBlankValue(src, KEY_CONFIDENCE);
        boolean validConfidence = isValidConfidence(rawConfidence);
        boolean newCategory = "00".equals(normalized.get(KEY_MAJOR_CODE))
                || "000".equals(normalized.get(KEY_MINOR_CODE))
                || NEW_CATEGORY.equals(normalized.get(KEY_MAJOR_NAME))
                || NEW_CATEGORY.equals(normalized.get(KEY_MINOR_NAME));
        String confidence = normalizeConfidence(rawConfidence);
        if (newCategory) {
            confidence = CONFIDENCE_LOW;
        }
        normalized.put(KEY_CONFIDENCE, confidence);
        normalized.put(
                KEY_CONFIDENCE_REASON,
                normalizeConfidenceReason(
                        firstNonBlankValue(src, KEY_CONFIDENCE_REASON, "低置信度解释"),
                        confidence,
                        validConfidence,
                        newCategory
                )
        );
        normalized.put(KEY_REVIEW_STATUS, CONFIDENCE_LOW.equals(confidence) ? REVIEW_REQUIRED : "");
        return normalized;
    }

    private String restoreClassificationMetadata(String sourceJson, String targetJson) {
        if (sourceJson == null || sourceJson.isBlank() || targetJson == null || targetJson.isBlank()) {
            return targetJson;
        }

        try {
            JsonNode sourceRoot = objectMapper.readTree(sourceJson);
            JsonNode targetRoot = objectMapper.readTree(targetJson);
            if (!targetRoot.isArray()) {
                return targetJson;
            }

            List<JsonNode> sourceItems = new ArrayList<>();
            if (sourceRoot.isArray()) {
                sourceRoot.forEach(sourceItems::add);
            } else if (sourceRoot.isObject()) {
                sourceItems.add(sourceRoot);
            }

            Map<String, ClassificationMetadata> metadataByClassification = new LinkedHashMap<>();
            Map<String, JsonNode> metadataByProblem = new LinkedHashMap<>();
            Set<String> ambiguousProblems = new HashSet<>();
            for (JsonNode source : sourceItems) {
                if (!source.isObject()) {
                    continue;
                }
                metadataByClassification.merge(
                        classificationKey(source),
                        classificationMetadata(source),
                        this::moreConservativeMetadata
                );
                String problem = source.path(KEY_PROBLEM).asText("").trim();
                if (!problem.isEmpty() && !ambiguousProblems.contains(problem)) {
                    if (metadataByProblem.containsKey(problem)) {
                        metadataByProblem.remove(problem);
                        ambiguousProblems.add(problem);
                    } else {
                        metadataByProblem.put(problem, source);
                    }
                }
            }

            for (int index = 0; index < targetRoot.size(); index++) {
                JsonNode target = targetRoot.get(index);
                if (!target.isObject()) {
                    continue;
                }

                ClassificationMetadata classificationMetadata =
                        metadataByClassification.get(classificationKey(target));
                JsonNode fallbackMetadata = null;
                if (classificationMetadata == null) {
                    fallbackMetadata = metadataByProblem.get(target.path(KEY_PROBLEM).asText("").trim());
                }
                if (classificationMetadata == null
                        && fallbackMetadata == null
                        && sourceItems.size() == targetRoot.size()) {
                    fallbackMetadata = sourceItems.get(index);
                }

                if (classificationMetadata == null) {
                    classificationMetadata = fallbackMetadata == null
                            ? new ClassificationMetadata(
                                    CONFIDENCE_LOW,
                                    UNMATCHED_METADATA_CONFIDENCE_REASON
                            )
                            : classificationMetadata(fallbackMetadata);
                }
                if (isNewCategory(target)) {
                    classificationMetadata = new ClassificationMetadata(
                            CONFIDENCE_LOW,
                            NEW_CATEGORY_CONFIDENCE_REASON
                    );
                }

                ((ObjectNode) target).put(KEY_CONFIDENCE, classificationMetadata.confidence());
                ((ObjectNode) target).put(
                        KEY_CONFIDENCE_REASON,
                        classificationMetadata.confidenceReason()
                );
                ((ObjectNode) target).put(
                        KEY_REVIEW_STATUS,
                        CONFIDENCE_LOW.equals(classificationMetadata.confidence()) ? REVIEW_REQUIRED : ""
                );
            }

            return objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(targetRoot);
        } catch (Exception e) {
            log.warn("恢复问题分类置信度元数据失败，保留下游原始结果", e);
            return targetJson;
        }
    }

    private String classificationKey(JsonNode node) {
        return String.join("\u001f",
                node.path(KEY_PROBLEM).asText("").trim(),
                node.path(KEY_MAJOR_CODE).asText("").trim(),
                node.path(KEY_MINOR_CODE).asText("").trim()
        );
    }

    private ClassificationMetadata classificationMetadata(JsonNode node) {
        if (node == null) {
            return new ClassificationMetadata(CONFIDENCE_LOW, INVALID_CONFIDENCE_REASON);
        }
        String rawConfidence = node.path(KEY_CONFIDENCE).asText("");
        boolean validConfidence = isValidConfidence(rawConfidence);
        boolean newCategory = isNewCategory(node);
        String confidence = newCategory ? CONFIDENCE_LOW : normalizeConfidence(rawConfidence);
        String confidenceReason = normalizeConfidenceReason(
                node.path(KEY_CONFIDENCE_REASON).asText(""),
                confidence,
                validConfidence,
                newCategory
        );
        return new ClassificationMetadata(confidence, confidenceReason);
    }

    private ClassificationMetadata moreConservativeMetadata(
            ClassificationMetadata first,
            ClassificationMetadata second) {
        int firstRank = confidenceRank(first.confidence());
        int secondRank = confidenceRank(second.confidence());
        if (firstRank < secondRank) {
            return first;
        }
        if (secondRank < firstRank) {
            return second;
        }
        if (confidenceReasonPriority(second.confidenceReason())
                > confidenceReasonPriority(first.confidenceReason())) {
            return second;
        }
        return first;
    }

    private int confidenceReasonPriority(String reason) {
        if (reason == null || reason.isBlank()) {
            return 0;
        }
        if (DEFAULT_LOW_CONFIDENCE_REASON.equals(reason)
                || INVALID_CONFIDENCE_REASON.equals(reason)) {
            return 1;
        }
        return 2;
    }

    private int confidenceRank(String confidence) {
        return switch (confidence) {
            case CONFIDENCE_LOW -> 0;
            case "medium" -> 1;
            default -> 2;
        };
    }

    private boolean isNewCategory(JsonNode node) {
        return "00".equals(node.path(KEY_MAJOR_CODE).asText("").trim())
                || "000".equals(node.path(KEY_MINOR_CODE).asText("").trim())
                || NEW_CATEGORY.equals(node.path(KEY_MAJOR_NAME).asText("").trim())
                || NEW_CATEGORY.equals(node.path(KEY_MINOR_NAME).asText("").trim());
    }

    private String normalizeConfidence(String value) {
        String confidence = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return ALLOWED_CONFIDENCE.contains(confidence) ? confidence : CONFIDENCE_LOW;
    }

    private boolean isValidConfidence(String value) {
        String confidence = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
        return ALLOWED_CONFIDENCE.contains(confidence);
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

    private String firstNonBlankValue(Map<String, Object> src, String... keys) {
        for (String key : keys) {
            Object value = src.get(key);
            if (value != null) {
                String text = value.toString().trim();
                if (!text.isEmpty()) {
                    return text;
                }
            }
        }
        return "";
    }

    private String getStringValue(Map<String, Object> src, String key) {
        Object value = src.get(key);
        return value == null ? "" : value.toString();
    }

    /**
     * 存储成功案例
     * @param info 客服与客户的对话文本
     * @param ragObjectJson 基于 RAG 分类后的结果 JSON 字符串
     * @param problem 用户问题
     * @param answer 客服的回答
     * @param reason 成功原因
     */
    private void insertSuccessCase(String info, String ragObjectJson, String problem, String answer, String reason) {
        String sql = """
                INSERT INTO success_cases(info, rag_object, problem, answer, reason, created_at, updated_at)
                VALUES (?, ?::jsonb, ?, ?, ?, ?, ?)
                """;

        Timestamp now = new Timestamp(System.currentTimeMillis());

        try {
            jdbcTemplate.update(sql,
                    info,
                    ragObjectJson == null ? "{}" : ragObjectJson,
                    problem,
                    answer,
                    reason,
                    now,
                    now
            );
            log.info("成功案例已保存: {} - {}", problem, reason);
        } catch (Exception e) {
            log.error("保存成功案例失败", e);
        }
    }

    /**
     * 存储失败案例
     * @param info 客服与客户的对话文本
     * @param ragClassifyResult 基于 RAG 分类后的结果 JSON 字符串
     * @param problem 用户问题
     * @param answer 客服的回答
     * @param reason 失败原因
     */
    private void insertFailedCase(String info, String ragClassifyResult, String problem, String answer, String reason) {

        String sql = """
                INSERT INTO failed_cases(info, rag_object, problem, answer, reason, created_at, updated_at)
                VALUES (?, ?::jsonb, ?, ?, ?, ?, ?)
                """;

        Timestamp now = new Timestamp(System.currentTimeMillis());

        try {
            jdbcTemplate.update(sql,
                    info,
                    ragClassifyResult == null ? "{}" : ragClassifyResult,
                    problem,
                    answer,
                    reason,
                    now,
                    now
            );
            log.info("失败案例已保存: {} - {}", problem, reason);
        } catch (Exception e) {
            log.error("保存失败案例失败", e);
        }
    }
}
