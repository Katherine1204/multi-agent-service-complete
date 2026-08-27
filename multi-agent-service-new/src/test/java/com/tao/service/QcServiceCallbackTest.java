package com.tao.service;

import com.tao.dto.QcRequest;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.client.RestTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.http.HttpStatus;

import java.util.List;

@SpringBootTest
class QcServiceCallbackTest {

    @Autowired
    private QcService qcService;

    @MockitoBean
    private MultiAgentService multiAgentService;

    @MockitoBean
    private RestTemplate restTemplate;

    @Test
    // keep QC callback test isolated from the multi-agent pipeline
    void testCallbackRetry() throws InterruptedException {
        // 模拟回调失败，然后成功
        Mockito.when(multiAgentService.buildQcResultList(Mockito.anyString())).thenReturn(List.of());
        Mockito.when(restTemplate.postForEntity(
                Mockito.anyString(), 
                Mockito.any(), 
                Mockito.eq(String.class)
        )).thenThrow(new RuntimeException("回调失败"))
          .thenReturn(ResponseEntity.status(HttpStatus.OK).body("OK"));

        QcRequest request = new QcRequest();
        request.setQcId("test-retry-123");
        request.setQcContent("测试内容");
        request.setCallbackUrl("http://localhost:8080/callback");
        request.setType("_dj");

        // 执行异步任务
        qcService.processAsync(request);
        
        // 等待任务完成
        Thread.sleep(2000);
        
        // 验证回调被调用了两次（第一次失败，第二次成功）
        Mockito.verify(restTemplate, Mockito.times(2)).postForEntity(
                Mockito.eq("http://localhost:8080/callback"), 
                Mockito.any(), 
                Mockito.eq(String.class)
        );
    }
}
