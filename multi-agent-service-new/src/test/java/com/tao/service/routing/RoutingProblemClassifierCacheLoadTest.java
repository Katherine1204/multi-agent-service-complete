package com.tao.service.routing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.tao.cache.CacheStatsSnapshot;
import com.tao.cache.QueryResultCache;
import com.tao.config.AgentProcessProperties;
import com.tao.config.ProblemClassifyProperties;
import com.tao.service.impl.CustomModelProblemClassifier;
import com.tao.service.impl.LlmProblemClassifier;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RoutingProblemClassifierCacheLoadTest {

    private static final String KEY_PROBLEM = "\u95ee\u9898";
    private static final String KEY_TARGET_PROBLEM = "\u9488\u5bf9\u7684\u95ee\u9898";

    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void shouldReportLowPeakMetrics() throws Exception {
        List<RequestInput> inputs = new ArrayList<>();
        for (int index = 0; index < 48; index++) {
            inputs.add(buildRequestInput("低峰问题 " + index, index % 2 == 0));
        }
        for (int index = 0; index < 12; index++) {
            inputs.add(buildRequestInput("低峰问题 " + index, index % 2 != 0));
        }

        ScenarioMetrics metrics = runSequentialScenario("low-peak", inputs);
        assertEquals(60, metrics.requests());
        assertEquals(12, metrics.hits());
        assertEquals(48, metrics.misses());
    }

    @Test
    void shouldReportHighPeakMetrics() throws Exception {
        List<RequestInput> inputs = new ArrayList<>();
        for (int round = 0; round < 10; round++) {
            for (int index = 0; index < 100; index++) {
                inputs.add(buildRequestInput("高峰问题 " + index, round % 2 == 0));
            }
        }

        ScenarioMetrics metrics = runSequentialScenario("high-peak", inputs);
        assertEquals(1_000, metrics.requests());
        assertEquals(900, metrics.hits());
        assertEquals(100, metrics.misses());
    }

    @Test
    void shouldReportBurstMetrics() throws Exception {
        QueryResultCache queryResultCache = new QueryResultCache(Duration.ofSeconds(300), System::currentTimeMillis);
        AtomicInteger backendCalls = new AtomicInteger();
        AgentNodeTimeoutSupport support = new AgentNodeTimeoutSupport();
        try {
            RoutingProblemClassifier classifier = newClassifier(queryResultCache, backendCalls, support);
            ExecutorService executorService = Executors.newFixedThreadPool(16);
            CountDownLatch ready = new CountDownLatch(500);
            CountDownLatch start = new CountDownLatch(1);
            List<Future<String>> futures = new ArrayList<>();
            for (int index = 0; index < 500; index++) {
                RequestInput input = buildRequestInput("突发高频问题", index % 2 == 0);
                futures.add(executorService.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    return classifier.classify(input.info(), input.problemJson());
                }));
            }

            assertTrue(ready.await(5, TimeUnit.SECONDS));
            long startedAt = System.nanoTime();
            start.countDown();
            try {
                for (Future<String> future : futures) {
                    String result = future.get(5, TimeUnit.SECONDS);
                    assertFalse(result.isBlank());
                    assertTrue(result.contains("突发 高频 问题"));
                }
            } finally {
                executorService.shutdownNow();
            }
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

            CacheStatsSnapshot stats = queryResultCache.getStats(RoutingProblemClassifier.CACHE_NAME);
            assertEquals(500, stats.requests());
            assertEquals(499, stats.hits());
            assertEquals(1, stats.misses());
            assertEquals(1, backendCalls.get());
            printMetrics("burst", stats, durationMs);
        } finally {
            support.shutdown();
        }
    }

    private ScenarioMetrics runSequentialScenario(String scenario, List<RequestInput> inputs) throws Exception {
        QueryResultCache queryResultCache = new QueryResultCache(Duration.ofSeconds(300), System::currentTimeMillis);
        AtomicInteger backendCalls = new AtomicInteger();
        AgentNodeTimeoutSupport support = new AgentNodeTimeoutSupport();
        try {
            RoutingProblemClassifier classifier = newClassifier(queryResultCache, backendCalls, support);
            long startedAt = System.nanoTime();
            for (RequestInput input : inputs) {
                String result = classifier.classify(input.info(), input.problemJson());
                assertFalse(result.isBlank());
                assertTrue(result.contains(normalize(input.expectedProblem())));
            }
            long durationMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);

            CacheStatsSnapshot stats = queryResultCache.getStats(RoutingProblemClassifier.CACHE_NAME);
            assertEquals(inputs.size(), stats.requests());
            assertEquals(inputs.size(), stats.hits() + stats.misses());
            assertEquals(stats.misses(), backendCalls.get());
            printMetrics(scenario, stats, durationMs);
            return new ScenarioMetrics(stats.requests(), stats.hits(), stats.misses(), durationMs);
        } finally {
            support.shutdown();
        }
    }

    private RoutingProblemClassifier newClassifier(
            QueryResultCache queryResultCache,
            AtomicInteger backendCalls,
            AgentNodeTimeoutSupport support) throws Exception {
        LlmProblemClassifier llmProblemClassifier = mock(LlmProblemClassifier.class);
        CustomModelProblemClassifier customModelProblemClassifier = mock(CustomModelProblemClassifier.class);

        when(customModelProblemClassifier.classify(anyString(), anyString())).thenAnswer(invocation -> {
            backendCalls.incrementAndGet();
            Thread.sleep(2L);
            String problem = normalize(objectMapper.readTree(invocation.getArgument(1)).path(KEY_PROBLEM).asText());
            ObjectNode node = objectMapper.createObjectNode();
            node.put(KEY_TARGET_PROBLEM, problem);
            node.put("\u95ee\u9898\u5927\u7c7b\u7f16\u53f7", "05");
            node.put("\u95ee\u9898\u5c0f\u7c7b\u7f16\u53f7", "001");
            return objectMapper.createArrayNode().add(node).toString();
        });

        ProblemClassifyProperties properties = new ProblemClassifyProperties();
        properties.setMode(ProblemClassifyProperties.Mode.CUSTOM);
        properties.setPrimary(ProblemClassifyProperties.ClassifierType.CUSTOM);
        properties.setFallbackToLlm(false);

        AgentProcessProperties agentProcessProperties = new AgentProcessProperties();
        agentProcessProperties.getClassify().setTimeoutMs(0L);

        return new RoutingProblemClassifier(
                llmProblemClassifier,
                customModelProblemClassifier,
                properties,
                agentProcessProperties,
                support,
                queryResultCache
        );
    }

    private RequestInput buildRequestInput(String logicalProblem, boolean padded) throws Exception {
        ObjectNode node = objectMapper.createObjectNode();
        node.put(KEY_PROBLEM, padded ? "  " + logicalProblem.replace(" ", "   ") + "  " : logicalProblem);
        String info = padded ? "  客服：请 说明   套餐费用  " : "客服：请说明套餐费用";
        return new RequestInput(info, objectMapper.writeValueAsString(node), logicalProblem);
    }

    private String normalize(String value) {
        return value == null ? "" : value.trim().replaceAll("\\s+", " ");
    }

    private void printMetrics(String scenario, CacheStatsSnapshot stats, long durationMs) {
        System.out.printf(
                Locale.ROOT,
                "%s requests=%d hits=%d misses=%d hit rate=%.2f%% durationMs=%d%n",
                scenario,
                stats.requests(),
                stats.hits(),
                stats.misses(),
                stats.hitRate() * 100D,
                durationMs
        );
    }

    private record RequestInput(String info, String problemJson, String expectedProblem) {
    }

    private record ScenarioMetrics(long requests, long hits, long misses, long durationMs) {
    }
}
