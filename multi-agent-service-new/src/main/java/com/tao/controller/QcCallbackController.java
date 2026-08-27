package com.tao.controller;

import com.tao.dto.ApiResponse;
import com.tao.dto.QcCallbackData;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.fasterxml.jackson.databind.ObjectMapper;

@Slf4j
@RestController
@RequestMapping("/qc")
@RequiredArgsConstructor
public class QcCallbackController {
    private final ObjectMapper objectMapper;
    @PostMapping("/callback")
    public ApiResponse<QcCallbackData> receiveCallback(@RequestBody ApiResponse<QcCallbackData> body) {
        if (body == null || body.data() == null) {
            return new ApiResponse<>(400, "INVALID_BODY", null);
        }
        try{
            String finalResult = objectMapper.writerWithDefaultPrettyPrinter().writeValueAsString(body);
            log.info("QC callback 最终结果: {}", finalResult);
        } catch (Exception e) {
            log.error("序列化回调数据失败", e);
        }
        return ApiResponse.success(body.data());
    }
}
