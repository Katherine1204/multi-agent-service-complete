package com.tao.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.config.ProblemResolveProperties;
import com.tao.dto.CustomExtractResponse;
import com.tao.service.api.ProblemResolver;
import com.tao.service.normalize.ProblemResolveNormalizer;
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
public class CustomModelProblemResolver implements ProblemResolver {

    private final ProblemResolveNormalizer problemResolveNormalizer;
    private final ProblemResolveProperties problemResolveProperties;
    private final ObjectMapper objectMapper;

    public CustomModelProblemResolver(
            ProblemResolveNormalizer problemResolveNormalizer,
            ProblemResolveProperties problemResolveProperties,
            ObjectMapper objectMapper) {
        this.problemResolveNormalizer = problemResolveNormalizer;
        this.problemResolveProperties = problemResolveProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String resolve(String info, String validAnswersJson) {
        String url = problemResolveProperties.getCustom().getUrl();
        if (!StringUtils.hasText(url)) {
            throw new IllegalStateException("problem.resolve.custom.url is not configured");
        }

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("info", info);
        requestBody.put("validAnswersJson", validAnswersJson);
        requestBody.put("items", parsePayload(validAnswersJson));

        CustomExtractResponse response = sendRequest(url, requestBody);
        if (response == null) {
            throw new IllegalStateException("custom resolve response is null");
        }
        if (response.getCode() != null && response.getCode() != 0) {
            throw new IllegalStateException("custom resolve failed: " + response.getMessage());
        }
        if (response.getData() == null || response.getData().isNull()) {
            log.warn("自定义问题解决判断模型返回空 data");
            return "[]";
        }

        String normalized = problemResolveNormalizer.normalize(response.getData());
        log.info("自定义问题解决判断模型输出归一化后结果: {}", normalized);
        return normalized;
    }

    private CustomExtractResponse sendRequest(String url, Map<String, Object> requestBody) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(problemResolveProperties.getCustom().getConnectTimeoutMs()))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofMillis(problemResolveProperties.getCustom().getReadTimeoutMs()))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(toJson(requestBody), StandardCharsets.UTF_8));

            String apiKey = problemResolveProperties.getCustom().getApiKey();
            if (StringUtils.hasText(apiKey)) {
                builder.header("Authorization", "Bearer " + apiKey);
            }

            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("custom resolve http error " + response.statusCode() + ": " + response.body());
            }
            return objectMapper.readValue(response.body(), CustomExtractResponse.class);
        } catch (Exception e) {
            throw new IllegalStateException("failed to call custom resolve service", e);
        }
    }

    private Object parsePayload(String validAnswersJson) {
        if (!StringUtils.hasText(validAnswersJson)) {
            return validAnswersJson;
        }
        try {
            JsonNode node = objectMapper.readTree(validAnswersJson);
            return node;
        } catch (Exception e) {
            log.warn("问题解决判断输入不是合法 JSON，回退为原始字符串透传");
            return validAnswersJson;
        }
    }

    private String toJson(Map<String, Object> requestBody) {
        try {
            return objectMapper.writeValueAsString(requestBody);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize custom resolve request", e);
        }
    }
}
