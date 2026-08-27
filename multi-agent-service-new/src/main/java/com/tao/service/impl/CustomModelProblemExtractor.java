package com.tao.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.config.ProblemExtractProperties;
import com.tao.dto.CustomExtractResponse;
import com.tao.service.api.ProblemExtractor;
import com.tao.service.normalize.ProblemExtractNormalizer;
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
public class CustomModelProblemExtractor implements ProblemExtractor {

    private final ProblemExtractNormalizer problemExtractNormalizer;
    private final ProblemExtractProperties problemExtractProperties;
    private final ObjectMapper objectMapper;

    public CustomModelProblemExtractor(
            ProblemExtractNormalizer problemExtractNormalizer,
            ProblemExtractProperties problemExtractProperties,
            ObjectMapper objectMapper) {
        this.problemExtractNormalizer = problemExtractNormalizer;
        this.problemExtractProperties = problemExtractProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String extract(String info) {
        String url = problemExtractProperties.getCustom().getUrl();
        if (!StringUtils.hasText(url)) {
            throw new IllegalStateException("problem.extract.custom.url is not configured");
        }

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("info", info);

        CustomExtractResponse response = sendRequest(url, requestBody);

        if (response == null) {
            throw new IllegalStateException("custom extraction response is null");
        }
        if (response.getCode() != null && response.getCode() != 0) {
            throw new IllegalStateException("custom extraction failed: " + response.getMessage());
        }
        if (response.getData() == null || response.getData().isNull()) {
            log.warn("自定义抽取模型返回空 data");
            return "[]";
        }

        String normalized = problemExtractNormalizer.normalize(response.getData());
        log.info("自定义抽取模型输出归一化后结果: {}", normalized);
        return normalized;
    }

    private CustomExtractResponse sendRequest(String url, Map<String, Object> requestBody) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(problemExtractProperties.getCustom().getConnectTimeoutMs()))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofMillis(problemExtractProperties.getCustom().getReadTimeoutMs()))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(toJson(requestBody), StandardCharsets.UTF_8));

            String apiKey = problemExtractProperties.getCustom().getApiKey();
            if (StringUtils.hasText(apiKey)) {
                builder.header("Authorization", "Bearer " + apiKey);
            }

            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("custom extraction http error " + response.statusCode() + ": " + response.body());
            }
            return objectMapper.readValue(response.body(), CustomExtractResponse.class);
        } catch (Exception e) {
            throw new IllegalStateException("failed to call custom extraction service", e);
        }
    }

    private String toJson(Map<String, Object> requestBody) {
        try {
            return objectMapper.writeValueAsString(requestBody);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize custom extraction request", e);
        }
    }
}
