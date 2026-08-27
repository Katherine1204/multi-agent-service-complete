package com.tao.service;

import com.tao.dto.QcRequest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

@SpringBootTest
class QcServiceConcurrencyTest {

    @Autowired
    private QcService qcService;

    @Test
    void testConcurrentRequests() throws InterruptedException {
        int concurrentRequests = 100;
        ExecutorService executorService = Executors.newFixedThreadPool(50);
        CountDownLatch latch = new CountDownLatch(concurrentRequests);
        AtomicInteger successCount = new AtomicInteger(0);

        long startTime = System.currentTimeMillis();

        for (int i = 0; i < concurrentRequests; i++) {
            final int requestId = i;
            executorService.submit(() -> {
                try {
                    QcRequest request = new QcRequest();
                    request.setQcId("test-concurrent-" + requestId);
                    request.setQcContent("测试内容 " + requestId);
                    request.setCallbackUrl("http://localhost:8080/callback");
                    request.setType("_dj");
                    
                    qcService.processAsync(request);
                    successCount.incrementAndGet();
                } finally {
                    latch.countDown();
                }
            });
        }

        latch.await(2, TimeUnit.MINUTES);
        executorService.shutdown();
        long endTime = System.currentTimeMillis();

        System.out.println("=== 并发测试结果 ===");
        System.out.println("总请求数: " + concurrentRequests);
        System.out.println("成功请求数: " + successCount.get());
        System.out.println("总耗时: " + (endTime - startTime) + "ms");
        System.out.println("吞吐量: " + (concurrentRequests * 1000.0 / (endTime - startTime)) + " req/s");
    }
}