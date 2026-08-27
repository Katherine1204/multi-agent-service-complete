package com.tao.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.client.RestTemplateBuilder;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.client.RestTemplate;

import java.time.Duration;
import java.util.concurrent.Executor;
import java.util.concurrent.ThreadPoolExecutor;

@Configuration
@EnableAsync
public class AppConfig {

    private final ProblemExtractProperties problemExtractProperties;

    public AppConfig(ProblemExtractProperties problemExtractProperties) {
        this.problemExtractProperties = problemExtractProperties;
    }

    @Value("${qc.executor.core-pool-size:4}")
    private int qcCorePoolSize;

    @Value("${qc.executor.max-pool-size:8}")
    private int qcMaxPoolSize;

    @Value("${qc.executor.queue-capacity:200}")
    private int qcQueueCapacity;

    @Value("${qc.executor.keep-alive-seconds:60}")
    private int qcKeepAliveSeconds;

    @Value("${qc.executor.allow-core-thread-timeout:false}")
    private boolean qcAllowCoreThreadTimeout;

    @Value("${qc.callback.connect-timeout-ms:2000}")
    private long qcConnectTimeoutMs;

    @Value("${qc.callback.read-timeout-ms:10000}")
    private long qcReadTimeoutMs;

    @Bean
    @Primary
    public RestTemplate restTemplate(RestTemplateBuilder builder) {
        return builder
                .connectTimeout(Duration.ofMillis(qcConnectTimeoutMs))
                .readTimeout(Duration.ofMillis(qcReadTimeoutMs))
                .build();
    }

    @Bean(name = "problemExtractRestTemplate")
    public RestTemplate problemExtractRestTemplate(RestTemplateBuilder builder) {
        return builder
                .connectTimeout(Duration.ofMillis(problemExtractProperties.getCustom().getConnectTimeoutMs()))
                .readTimeout(Duration.ofMillis(problemExtractProperties.getCustom().getReadTimeoutMs()))
                .build();
    }

    @Bean(name = "qcTaskExecutor")
    public Executor qcTaskExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(qcCorePoolSize);
        executor.setMaxPoolSize(qcMaxPoolSize);
        executor.setQueueCapacity(qcQueueCapacity);
        executor.setKeepAliveSeconds(qcKeepAliveSeconds);
        executor.setAllowCoreThreadTimeOut(qcAllowCoreThreadTimeout);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        executor.setThreadNamePrefix("qc-");
        executor.initialize();
        return executor;
    }
}
