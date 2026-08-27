package com.tao.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.config.ProblemClassifyProperties;
import com.tao.dto.CustomExtractResponse;
import com.tao.service.api.ProblemClassifier;
import com.tao.service.normalize.ProblemClassifyNormalizer;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

@Slf4j
@Component
public class CustomModelProblemClassifier implements ProblemClassifier {

    private final ProblemClassifyNormalizer problemClassifyNormalizer;
    private final ProblemClassifyProperties problemClassifyProperties;
    private final ObjectMapper objectMapper;

    public CustomModelProblemClassifier(
            ProblemClassifyNormalizer problemClassifyNormalizer,
            ProblemClassifyProperties problemClassifyProperties,
            ObjectMapper objectMapper) {
        this.problemClassifyNormalizer = problemClassifyNormalizer;
        this.problemClassifyProperties = problemClassifyProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String classify(String info, String problemExactJson) {
        String url = problemClassifyProperties.getCustom().getUrl();
        if (!StringUtils.hasText(url)) {
            throw new IllegalStateException("problem.classify.custom.url is not configured");
        }

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("info", info);
        requestBody.put("problem", problemExactJson);
        requestBody.put("problems", parseProblemPayload(problemExactJson));

        CustomExtractResponse response = sendRequest(url, requestBody);

        if (response == null) {
            throw new IllegalStateException("custom classification response is null");
        }
        if (response.getCode() != null && response.getCode() != 0) {
            throw new IllegalStateException("custom classification failed: " + response.getMessage());
        }
        if (response.getData() == null || response.getData().isNull()) {
            log.warn("自定义分类模型返回空 data");
            return "[]";
        }

        String normalized = problemClassifyNormalizer.normalize(response.getData());
        log.info("自定义分类模型输出归一化后结果: {}", normalized);
        return normalized;
    }

    private CustomExtractResponse sendRequest(String url, Map<String, Object> requestBody) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(problemClassifyProperties.getCustom().getConnectTimeoutMs()))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofMillis(problemClassifyProperties.getCustom().getReadTimeoutMs()))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(toJson(requestBody), StandardCharsets.UTF_8));

            String apiKey = problemClassifyProperties.getCustom().getApiKey();
            if (StringUtils.hasText(apiKey)) {
                builder.header("Authorization", "Bearer " + apiKey);
            }

            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("custom classification http error " + response.statusCode() + ": " + response.body());
            }
            return objectMapper.readValue(response.body(), CustomExtractResponse.class);
        } catch (Exception e) {
            throw new IllegalStateException("failed to call custom classification service", e);
        }
    }

    private Object parseProblemPayload(String problemExactJson) {
        if (!StringUtils.hasText(problemExactJson)) {
            return problemExactJson;
        }
        try {
            JsonNode node = objectMapper.readTree(problemExactJson);
            return node;
        } catch (Exception e) {
            log.warn("分类问题列表不是合法 JSON，回退为原始字符串透传");
            return problemExactJson;
        }
    }

    private String toJson(Map<String, Object> requestBody) {
        try {
            return objectMapper.writeValueAsString(requestBody);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize custom classification request", e);
        }
    }
}
