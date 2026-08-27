package com.tao.service;

import com.tao.dto.ApiResponse;
import com.tao.dto.QcCallbackData;
import com.tao.dto.QcRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class QcService {
    private final MultiAgentService multiAgentService;
    private final RestTemplate restTemplate;
    protected final ObjectMapper objectMapper;

    @Value("${qc.callback.retry.max-attempts:3}")
    private int callbackMaxAttempts;

    @Value("${qc.callback.retry.backoff-ms:500}")
    private long callbackBackoffMs;

    @Async("qcTaskExecutor")
    public void processAsync(QcRequest request) {
        List<Map<String, Object>> respList = List.of();
        try {
            respList = multiAgentService.buildQcResultList(request.getQcContent());
        } catch (Exception e) {
            log.error("QC ???? qcId={}", request.getQcId(), e);
        }

        sendCallback(request, respList);
    }

    private void sendCallback(QcRequest request, List<Map<String, Object>> respList) {
        QcCallbackData data = new QcCallbackData(request.getQcId(), request.getType(), respList);
        ApiResponse<QcCallbackData> body = ApiResponse.success(data);

        int maxAttempts = Math.max(callbackMaxAttempts, 1);
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                restTemplate.postForEntity(request.getCallbackUrl(), body, String.class);
                log.info("QC ?????? qcId={} url={}", request.getQcId(), request.getCallbackUrl());
                return;
            } catch (Exception e) {
                if (attempt >= maxAttempts) {
                    log.error("QC ??????, ???????? qcId={} url={}", request.getQcId(), request.getCallbackUrl(), e);
                    return;
                }
                log.warn("QC ??????, ???? attempt={}/{} qcId={} url={}", attempt, maxAttempts, request.getQcId(), request.getCallbackUrl(), e);
                if (callbackBackoffMs > 0) {
                    try {
                        Thread.sleep(callbackBackoffMs);
                    } catch (InterruptedException ie) {
                        Thread.currentThread().interrupt();
                        log.warn("QC ??????? qcId={} url={}", request.getQcId(), request.getCallbackUrl());
                        return;
                    }
                }
            }
        }
    }
}
