package com.tao.service.routing;

import com.tao.cache.CacheStatsSnapshot;
import com.tao.cache.QueryResultCache;
import com.tao.config.AgentProcessProperties;
import com.tao.config.ProblemExtractProperties;
import com.tao.service.impl.CustomModelProblemExtractor;
import com.tao.service.impl.LlmProblemExtractor;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RoutingProblemExtractorCacheTest {

    @Test
    void shouldReuseNormalizedExtractInputAndRespectTtl() {
        LlmProblemExtractor llmProblemExtractor = mock(LlmProblemExtractor.class);
        CustomModelProblemExtractor customModelProblemExtractor = mock(CustomModelProblemExtractor.class);
        ProblemExtractProperties properties = new ProblemExtractProperties();
        properties.setMode(ProblemExtractProperties.Mode.CUSTOM);
        properties.setFallbackToLlm(false);

        AgentProcessProperties agentProcessProperties = new AgentProcessProperties();
        agentProcessProperties.getExtract().setTimeoutMs(0L);

        AtomicLong now = new AtomicLong(0L);
        QueryResultCache queryResultCache = new QueryResultCache(Duration.ofSeconds(300), now::get);
        AtomicInteger backendCalls = new AtomicInteger();
        when(customModelProblemExtractor.extract(anyString())).thenAnswer(invocation -> {
            backendCalls.incrementAndGet();
            return "[{\"问题\":\"套餐费用\"}]";
        });

        AgentNodeTimeoutSupport support = new AgentNodeTimeoutSupport();
        try {
            RoutingProblemExtractor extractor = new RoutingProblemExtractor(
                    llmProblemExtractor,
                    customModelProblemExtractor,
                    properties,
                    agentProcessProperties,
                    support,
                    queryResultCache
            );

            String first = extractor.extract("  客户：请帮我说明   套餐费用  ");
            String second = extractor.extract("客户：请帮我说明 套餐费用");
            now.addAndGet(301_000L);
            String third = extractor.extract("客户：请帮我说明 套餐费用");

            CacheStatsSnapshot stats = queryResultCache.getStats(RoutingProblemExtractor.CACHE_NAME);
            assertEquals(first, second);
            assertEquals(first, third);
            assertEquals(2, backendCalls.get());
            assertEquals(3, stats.requests());
            assertEquals(1, stats.hits());
            assertEquals(2, stats.misses());
        } finally {
            support.shutdown();
        }
    }
}
