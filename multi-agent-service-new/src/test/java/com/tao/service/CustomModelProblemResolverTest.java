package com.tao.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.config.ProblemResolveProperties;
import com.tao.service.impl.CustomModelProblemResolver;
import com.tao.service.normalize.ProblemResolveNormalizer;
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
class CustomModelProblemResolverTest {

    private static final String KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898";
    private static final String KEY_MAJOR_CODE = "\u95ee\u9898\u5927\u7c7b\u7f16\u53f7";
    private static final String KEY_MAJOR_NAME = "\u95ee\u9898\u5927\u7c7b\u540d\u79f0";
    private static final String KEY_MINOR_CODE = "\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7";
    private static final String KEY_MINOR_NAME = "\u95ee\u9898\u5c0f\u7c7b\u540d\u79f0";
    private static final String KEY_ANSWER = "\u5ba2\u670d\u56de\u7b54";
    private static final String KEY_VALID = "\u5224\u65ad\u56de\u7b54\u662f\u5426\u6709\u6548";
    private static final String KEY_VALID_REASON = "\u5224\u65ad\u539f\u56e0";
    private static final String KEY_RESOLVED = "\u5224\u65ad\u662f\u5426\u89e3\u51b3\u95ee\u9898";
    private static final String KEY_RESOLVED_REASON = "\u89e3\u51b3\u95ee\u9898\u7684\u5224\u65ad\u539f\u56e0";
    private static final String KEY_RAW_SUMMARY = "\u539f\u6587\u6458\u8981";
    private static final String KEY_EXPLAIN = "\u89e3\u91ca";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldResolveProblemsViaPythonService() throws Exception {
        ProblemResolveProperties properties = buildProperties();
        String healthUrl = buildHealthUrl(properties.getCustom().getUrl());
        boolean available = isPythonServiceAvailable(healthUrl, properties);
        Assumptions.assumeTrue(
                available,
                () -> "Python problem resolved service is unavailable, start it first: " + healthUrl
        );

        CustomModelProblemResolver resolver = new CustomModelProblemResolver(
                new ProblemResolveNormalizer(objectMapper),
                properties,
                objectMapper
        );

        String info = """
                客户：为什么这个月多扣了10元？
                客服：这是上月增值包自动续订产生的费用。
                客户：那怎么取消？
                客服：回复TD到10010即可取消，下个月不会再扣费。
                """;

        String validAnswersJson = buildValidAnswersJson(
                validAnswerItem(
                        "咨询多扣费原因",
                        "A01",
                        "费用争议",
                        "A0101",
                        "多扣费咨询",
                        "这是上月增值包自动续订产生的费用，回复TD到10010即可取消，下个月不会再扣费。",
                        "是",
                        "回答解释了原因并给出明确处理方式",
                        "客户询问本月多扣10元的原因",
                        "客户需要解释扣费来源并给出取消方式"
                )
        );

        String result = resolver.resolve(info, validAnswersJson);
        log.info("Python problem resolved service result: {}", result);

        assertFalse(result == null || result.isBlank(), "Problem resolved result must not be blank");

        JsonNode root = objectMapper.readTree(result);
        assertTrue(root.isArray(), "Problem resolved result must be a JSON array");
        assertTrue(root.size() > 0, "Problem resolved result should contain at least one item");

        JsonNode first = root.get(0);
        assertTrue(first.has(KEY_TARGET_PROBLEM), "Missing field: " + KEY_TARGET_PROBLEM);
        assertTrue(first.has(KEY_MAJOR_CODE), "Missing field: " + KEY_MAJOR_CODE);
        assertTrue(first.has(KEY_MAJOR_NAME), "Missing field: " + KEY_MAJOR_NAME);
        assertTrue(first.has(KEY_MINOR_CODE), "Missing field: " + KEY_MINOR_CODE);
        assertTrue(first.has(KEY_MINOR_NAME), "Missing field: " + KEY_MINOR_NAME);
        assertTrue(first.has(KEY_ANSWER), "Missing field: " + KEY_ANSWER);
        assertTrue(first.has(KEY_VALID), "Missing field: " + KEY_VALID);
        assertTrue(first.has(KEY_VALID_REASON), "Missing field: " + KEY_VALID_REASON);
        assertTrue(first.has(KEY_RESOLVED), "Missing field: " + KEY_RESOLVED);
        assertTrue(first.has(KEY_RESOLVED_REASON), "Missing field: " + KEY_RESOLVED_REASON);
        assertTrue(first.has(KEY_RAW_SUMMARY), "Missing field: " + KEY_RAW_SUMMARY);
        assertTrue(first.has(KEY_EXPLAIN), "Missing field: " + KEY_EXPLAIN);
    }

    @Test
    void shouldResolveProblemsFromRealConversation() throws Exception {
        ProblemResolveProperties properties = buildProperties();
        String healthUrl = buildHealthUrl(properties.getCustom().getUrl());
        boolean available = isPythonServiceAvailable(healthUrl, properties);
        Assumptions.assumeTrue(
                available,
                () -> "Python problem resolved service is unavailable, start it first: " + healthUrl
        );

        CustomModelProblemResolver resolver = new CustomModelProblemResolver(
                new ProblemResolveNormalizer(objectMapper),
                properties,
                objectMapper
        );

        String info = """
                客户：我这个套餐为什么下个月要涨到39元？
                客服：您现在的活动价到期了，下个月恢复原价39元。
                客户：有没有更便宜的？
                客服：目前5G最低是24元，5月会上线8元保号套餐，我先帮您备注，到时可以办理。
                客户：那现在能直接改成8元吗？
                客服：现在不能直接改成8元，但我已经给您备注了，5月再联系您办理。
                """;

        String validAnswersJson = buildValidAnswersJson(
                validAnswerItem(
                        "咨询套餐涨价原因",
                        "B01",
                        "资费争议",
                        "B0101",
                        "套餐调价咨询",
                        "您现在的活动价到期了，下个月恢复原价39元。",
                        "是",
                        "回答直接解释了涨价原因",
                        "客户询问下个月为何涨到39元",
                        "客户需要了解调价原因"
                ),
                validAnswerItem(
                        "询问能否改成更低套餐",
                        "B02",
                        "套餐变更",
                        "B0201",
                        "降档办理",
                        "现在不能直接改成8元，但我已经给您备注了，5月再联系您办理。",
                        "是",
                        "回答说明了当前限制并给出后续处理安排",
                        "客户希望改成更便宜的套餐",
                        "客户想确认是否能立即降档"
                )
        );

        String result = resolver.resolve(info, validAnswersJson);
        log.info("Real conversation problem resolved result: {}", result);

        assertFalse(result == null || result.isBlank(), "Problem resolved result must not be blank");

        JsonNode root = objectMapper.readTree(result);
        assertTrue(root.isArray(), "Problem resolved result must be a JSON array");
        assertTrue(root.size() > 0, "Real conversation problem resolved result should contain at least one item");

        boolean hasUsableJudgement = false;
        for (JsonNode item : root) {
            if (item.has(KEY_RESOLVED) && !item.path(KEY_RESOLVED).asText("").isBlank()) {
                hasUsableJudgement = true;
                break;
            }
        }
        assertTrue(hasUsableJudgement, "At least one item should contain a non-blank resolved judgement");
    }

    private ObjectNode validAnswerItem(
            String targetProblem,
            String majorCode,
            String majorName,
            String minorCode,
            String minorName,
            String answer,
            String valid,
            String validReason,
            String rawSummary,
            String explain) {
        ObjectNode node = objectMapper.createObjectNode();
        node.put(KEY_TARGET_PROBLEM, targetProblem);
        node.put(KEY_MAJOR_CODE, majorCode);
        node.put(KEY_MAJOR_NAME, majorName);
        node.put(KEY_MINOR_CODE, minorCode);
        node.put(KEY_MINOR_NAME, minorName);
        node.put(KEY_ANSWER, answer);
        node.put(KEY_VALID, valid);
        node.put(KEY_VALID_REASON, validReason);
        node.put(KEY_RAW_SUMMARY, rawSummary);
        node.put(KEY_EXPLAIN, explain);
        return node;
    }

    private String buildValidAnswersJson(ObjectNode... items) throws Exception {
        ArrayNode array = objectMapper.createArrayNode();
        for (ObjectNode item : items) {
            array.add(item);
        }
        return objectMapper.writeValueAsString(array);
    }

    private ProblemResolveProperties buildProperties() {
        ProblemResolveProperties properties = new ProblemResolveProperties();
        properties.setMode(ProblemResolveProperties.Mode.CUSTOM);

        String url = firstNonBlank(
                System.getProperty("python.resolve.url"),
                System.getenv("PYTHON_RESOLVE_URL"),
                "http://127.0.0.1:9004/resolve"
        );
        properties.getCustom().setUrl(url);
        properties.getCustom().setConnectTimeoutMs(Long.parseLong(firstNonBlank(
                System.getProperty("python.resolve.connect-timeout-ms"),
                "2000"
        )));
        properties.getCustom().setReadTimeoutMs(Long.parseLong(firstNonBlank(
                System.getProperty("python.resolve.read-timeout-ms"),
                "120000"
        )));
        return properties;
    }

    private boolean isPythonServiceAvailable(String healthUrl, ProblemResolveProperties properties) {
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
            log.warn("Python problem resolved service health check failed: {}", healthUrl, e);
            return false;
        }
    }

    private String buildHealthUrl(String resolveUrl) {
        if (resolveUrl.endsWith("/resolve")) {
            return resolveUrl.substring(0, resolveUrl.length() - "/resolve".length()) + "/health";
        }
        return resolveUrl;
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
