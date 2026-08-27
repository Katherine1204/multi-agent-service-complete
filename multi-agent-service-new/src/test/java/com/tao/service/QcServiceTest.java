package com.tao.service;

import com.tao.dto.QcRequest;
import com.tao.dto.QcCallbackData;
import com.tao.dto.ApiResponse;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.client.RestTemplate;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.List;
import java.util.Map;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class QcServiceTest {

    @Mock
    private MultiAgentService multiAgentService;
    
    @Mock
    private RestTemplate restTemplate;
    
    @Mock
    private ObjectMapper objectMapper;
    
    @InjectMocks
    private QcService qcService;

    @Test
    void testProcessAsync() {
        // 准备测试数据
        QcRequest request = new QcRequest();
        request.setQcId("test-123");
        request.setQcContent("测试内容");
        request.setCallbackUrl("http://localhost:8080/callback");
        request.setType("_dj");
        
        // 模拟依赖
        when(multiAgentService.buildQcResultList(anyString())).thenReturn(List.of());
        
        // 执行测试
        qcService.processAsync(request);
        
        // 验证
        verify(multiAgentService, times(1)).buildQcResultList("测试内容");
        verify(restTemplate, times(1)).postForEntity(
            eq("http://localhost:8080/callback"), 
            any(ApiResponse.class), 
            eq(String.class)
        );
    }

    @Test
    void testProcessAsyncWithException() {
        // 准备测试数据
        QcRequest request = new QcRequest();
        request.setQcId("test-456");
        request.setQcContent("测试内容");
        request.setCallbackUrl("http://localhost:8080/callback");
        request.setType("_dj");
        
        // 模拟异常
        when(multiAgentService.buildQcResultList(anyString())).thenThrow(new RuntimeException("处理失败"));
        
        // 执行测试
        qcService.processAsync(request);
        
        // 验证
        verify(multiAgentService, times(1)).buildQcResultList("测试内容");
        verify(restTemplate, times(1)).postForEntity(
            eq("http://localhost:8080/callback"), 
            any(ApiResponse.class), 
            eq(String.class)
        );
    }
}