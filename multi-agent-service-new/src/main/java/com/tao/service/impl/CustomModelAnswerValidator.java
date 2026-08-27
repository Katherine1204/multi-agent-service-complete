package com.tao.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.tao.config.AnswerValidateProperties;
import com.tao.dto.CustomExtractResponse;
import com.tao.service.api.AnswerValidator;
import com.tao.service.normalize.AnswerValidateNormalizer;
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
public class CustomModelAnswerValidator implements AnswerValidator {

    private final AnswerValidateNormalizer answerValidateNormalizer;
    private final AnswerValidateProperties answerValidateProperties;
    private final ObjectMapper objectMapper;

    public CustomModelAnswerValidator(
            AnswerValidateNormalizer answerValidateNormalizer,
            AnswerValidateProperties answerValidateProperties,
            ObjectMapper objectMapper) {
        this.answerValidateNormalizer = answerValidateNormalizer;
        this.answerValidateProperties = answerValidateProperties;
        this.objectMapper = objectMapper;
    }

    @Override
    public String validate(String info, String ragClassifyResult) {
        String url = answerValidateProperties.getCustom().getUrl();
        if (!StringUtils.hasText(url)) {
            throw new IllegalStateException("problem.answer-validate.custom.url is not configured");
        }

        Map<String, Object> requestBody = new LinkedHashMap<>();
        requestBody.put("info", info);
        requestBody.put("ragJson", ragClassifyResult);
        requestBody.put("rag", parseRagPayload(ragClassifyResult));

        CustomExtractResponse response = sendRequest(url, requestBody);
        if (response == null) {
            throw new IllegalStateException("custom answer validation response is null");
        }
        if (response.getCode() != null && response.getCode() != 0) {
            throw new IllegalStateException("custom answer validation failed: " + response.getMessage());
        }
        if (response.getData() == null || response.getData().isNull()) {
            log.warn("自定义回答有效性判断模型返回空 data");
            return "[]";
        }

        String normalized = answerValidateNormalizer.normalize(response.getData());
        log.info("自定义回答有效性判断模型输出归一化后结果: {}", normalized);
        return normalized;
    }

    private CustomExtractResponse sendRequest(String url, Map<String, Object> requestBody) {
        try {
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofMillis(answerValidateProperties.getCustom().getConnectTimeoutMs()))
                    .version(HttpClient.Version.HTTP_1_1)
                    .build();

            HttpRequest.Builder builder = HttpRequest.newBuilder()
                    .uri(URI.create(url))
                    .version(HttpClient.Version.HTTP_1_1)
                    .timeout(Duration.ofMillis(answerValidateProperties.getCustom().getReadTimeoutMs()))
                    .header("Content-Type", "application/json; charset=UTF-8")
                    .header("Accept", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(toJson(requestBody), StandardCharsets.UTF_8));

            String apiKey = answerValidateProperties.getCustom().getApiKey();
            if (StringUtils.hasText(apiKey)) {
                builder.header("Authorization", "Bearer " + apiKey);
            }

            HttpResponse<String> response = client.send(builder.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() >= 400) {
                throw new IllegalStateException("custom answer validation http error " + response.statusCode() + ": " + response.body());
            }
            return objectMapper.readValue(response.body(), CustomExtractResponse.class);
        } catch (Exception e) {
            throw new IllegalStateException("failed to call custom answer validation service", e);
        }
    }

    private Object parseRagPayload(String ragClassifyResult) {
        if (!StringUtils.hasText(ragClassifyResult)) {
            return ragClassifyResult;
        }
        try {
            JsonNode node = objectMapper.readTree(ragClassifyResult);
            return node;
        } catch (Exception e) {
            log.warn("回答有效性判断的 RAG 结果不是合法 JSON，回退为原始字符串透传");
            return ragClassifyResult;
        }
    }

    private String toJson(Map<String, Object> requestBody) {
        try {
            return objectMapper.writeValueAsString(requestBody);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("failed to serialize custom answer validation request", e);
        }
    }
}
