package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.config.AnswerValidateProperties;
import com.tao.service.impl.CustomModelAnswerValidator;
import com.tao.service.normalize.AnswerValidateNormalizer;
import lombok.extern.slf4j.Slf4j;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

@Slf4j
class CustomModelAnswerValidatorTest {

    private static final String KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898";
    private static final String KEY_MAJOR_CODE = "\u95ee\u9898\u5927\u7c7b\u7f16\u53f7";
    private static final String KEY_MAJOR_NAME = "\u95ee\u9898\u5927\u7c7b\u540d\u79f0";
    private static final String KEY_MINOR_CODE = "\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7";
    private static final String KEY_MINOR_NAME = "\u95ee\u9898\u5c0f\u7c7b\u540d\u79f0";
    private static final String KEY_ANSWER = "\u5ba2\u670d\u56de\u7b54";
    private static final String KEY_VALID = "\u5224\u65ad\u56de\u7b54\u662f\u5426\u6709\u6548";
    private static final String KEY_VALID_REASON = "\u5224\u65ad\u539f\u56e0";
    private static final String KEY_RAW_SUMMARY = "\u539f\u6587\u6458\u8981";
    private static final String KEY_EXPLAIN = "\u89e3\u91ca";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldValidateAnswersViaPythonService() throws Exception {
        AnswerValidateProperties properties = buildProperties();
        String healthUrl = buildHealthUrl(properties.getCustom().getUrl());
        boolean available = isPythonServiceAvailable(healthUrl, properties);
        Assumptions.assumeTrue(
                available,
                () -> "Python answer validity service is unavailable, start it first: " + healthUrl
        );

        CustomModelAnswerValidator validator = new CustomModelAnswerValidator(
                new AnswerValidateNormalizer(objectMapper),
                properties,
                objectMapper
        );

        String info = """
                客户：为什么这个月多扣了10元？
                客服：这是上月增值包自动续订产生的费用。
                客户：那怎么取消？
                客服：回复TD到10010即可取消，下个月不会再扣费。
                """;

        String ragJson = buildRagJson(
                ragItem(
                        "咨询多扣费原因",
                        "A01",
                        "费用争议",
                        "A0101",
                        "多扣费咨询",
                        "这是上月增值包自动续订产生的费用，回复TD到10010即可取消，下个月不会再扣费。",
                        "客户询问本月多扣10元的原因",
                        "客户需要解释扣费来源并给出取消方式"
                )
        );

        String result = validator.validate(info, ragJson);
        log.info("Python answer validity service result: {}", result);

        assertFalse(result == null || result.isBlank(), "Answer validity result must not be blank");

        JsonNode root = objectMapper.readTree(result);
        assertTrue(root.isArray(), "Answer validity result must be a JSON array");
        assertTrue(root.size() > 0, "Answer validity result should contain at least one item");

        JsonNode first = root.get(0);
        assertTrue(first.has(KEY_TARGET_PROBLEM), "Missing field: " + KEY_TARGET_PROBLEM);
        assertTrue(first.has(KEY_MAJOR_CODE), "Missing field: " + KEY_MAJOR_CODE);
        assertTrue(first.has(KEY_MAJOR_NAME), "Missing field: " + KEY_MAJOR_NAME);
        assertTrue(first.has(KEY_MINOR_CODE), "Missing field: " + KEY_MINOR_CODE);
        assertTrue(first.has(KEY_MINOR_NAME), "Missing field: " + KEY_MINOR_NAME);
        assertTrue(first.has(KEY_ANSWER), "Missing field: " + KEY_ANSWER);
        assertTrue(first.has(KEY_VALID), "Missing field: " + KEY_VALID);
        assertTrue(first.has(KEY_VALID_REASON), "Missing field: " + KEY_VALID_REASON);
        assertTrue(first.has(KEY_RAW_SUMMARY), "Missing field: " + KEY_RAW_SUMMARY);
        assertTrue(first.has(KEY_EXPLAIN), "Missing field: " + KEY_EXPLAIN);
    }

    @Test
    void shouldValidateAnswersFromRealConversation() throws Exception {
        AnswerValidateProperties properties = buildProperties();
        String healthUrl = buildHealthUrl(properties.getCustom().getUrl());
        boolean available = isPythonServiceAvailable(healthUrl, properties);
        Assumptions.assumeTrue(
                available,
                () -> "Python answer validity service is unavailable, start it first: " + healthUrl
        );

        CustomModelAnswerValidator validator = new CustomModelAnswerValidator(
                new AnswerValidateNormalizer(objectMapper),
                properties,
                objectMapper
        );

        String info = """
                客户：我这个套餐为什么下个月要涨到39元？
                客服：您现在的活动价到期了，下个月恢复原价39元。
                客户：有没有更便宜的？
                客服：目前5G最低是24元，5月会上线8元保号套餐，我先帮您备注，到时可以办理。
                客户：那你现在能直接帮我改成最低的吗？
                客服：现在不能直接改成8元，但我可以先给您备注，5月再联系您办理。
                """;

        String ragJson = buildRagJson(
                ragItem(
                        "咨询套餐涨价原因",
                        "B01",
                        "资费争议",
                        "B0101",
                        "套餐调价咨询",
                        "您现在的活动价到期了，下个月恢复原价39元。",
                        "客户询问下个月为何涨到39元",
                        "客户需要了解调价原因"
                ),
                ragItem(
                        "询问能否改成更低套餐",
                        "B02",
                        "套餐变更",
                        "B0201",
                        "降档办理",
                        "目前5G最低是24元，5月会上线8元保号套餐，我先帮您备注，到时可以办理。",
                        "客户希望改成更便宜的套餐",
                        "客户想确认是否能立即降档"
                )
        );

        String result = validator.validate(info, ragJson);
        log.info("Real conversation answer validity result: {}", result);

        assertFalse(result == null || result.isBlank(), "Answer validity result must not be blank");

        JsonNode root = objectMapper.readTree(result);
        assertTrue(root.isArray(), "Answer validity result must be a JSON array");
        assertTrue(root.size() > 0, "Real conversation answer validity should contain at least one item");

        boolean hasUsableJudgement = false;
        for (JsonNode item : root) {
            if (item.has(KEY_VALID) && !item.path(KEY_VALID).asText("").isBlank()) {
                hasUsableJudgement = true;
                break;
            }
        }
        assertTrue(hasUsableJudgement, "At least one item should contain a non-blank validity judgement");
    }

    private ObjectNode ragItem(
            String targetProblem,
            String majorCode,
            String majorName,
            String minorCode,
            String minorName,
            String answer,
            String rawSummary,
            String explain) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put(KEY_TARGET_PROBLEM, targetProblem);
        node.put(KEY_MAJOR_CODE, majorCode);
        node.put(KEY_MAJOR_NAME, majorName);
        node.put(KEY_MINOR_CODE, minorCode);
        node.put(KEY_MINOR_NAME, minorName);
        node.put(KEY_ANSWER, answer);
        node.put(KEY_RAW_SUMMARY, rawSummary);
        node.put(KEY_EXPLAIN, explain);
        return node;
    }

    private String buildRagJson(ObjectNode... items) throws Exception {
        ArrayNode array = objectMapper.createArrayNode();
        for (ObjectNode item : items) {
            array.add(item);
        }
        return objectMapper.writeValueAsString(array);
    }

    private AnswerValidateProperties buildProperties() {
        AnswerValidateProperties properties = new AnswerValidateProperties();
        properties.setMode(AnswerValidateProperties.Mode.CUSTOM);

        String url = firstNonBlank(
                System.getProperty("python.answer-validate.url"),
                System.getenv("PYTHON_ANSWER_VALIDATE_URL"),
                "http://127.0.0.1:9003/validate"
        );
        properties.getCustom().setUrl(url);
        properties.getCustom().setConnectTimeoutMs(Long.parseLong(firstNonBlank(
                System.getProperty("python.answer-validate.connect-timeout-ms"),
                "2000"
        )));
        properties.getCustom().setReadTimeoutMs(Long.parseLong(firstNonBlank(
                System.getProperty("python.answer-validate.read-timeout-ms"),
                "120000"
        )));
        return properties;
    }

    private boolean isPythonServiceAvailable(String healthUrl, AnswerValidateProperties properties) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(properties.getCustom().getConnectTimeoutMs()))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(healthUrl))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofMillis(properties.getCustom().getReadTimeoutMs()))
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            return response.statusCode() < 400 && response.body() != null && !response.body().isBlank();
        } catch (Exception e) {
            log.warn("Python answer validity service health check failed: {}", healthUrl, e);
            return false;
        }
    }

    private String buildHealthUrl(String validateUrl) {
        if (validateUrl.endsWith("/validate")) {
            return validateUrl.substring(0, validateUrl.length() - "/validate".length()) + "/health";
        }
        return validateUrl;
    }

    private String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return "";
    }
}
