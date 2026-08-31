package com.tao.rag;

import com.tao.cache.CacheStatsSnapshot;
import com.tao.cache.QueryResultCache;
import org.junit.jupiter.api.Test;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementSetter;
import org.springframework.jdbc.core.RowMapper;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ObjectionCategoryPgVectorStoreCacheTest {

    @Test
    void shouldReuseCachedSimilaritySearchForNormalizedQuery() {
        EmbeddingModel embeddingModel = mock(EmbeddingModel.class);
        JdbcTemplate jdbcTemplate = mock(JdbcTemplate.class);
        AtomicLong now = new AtomicLong(0L);
        QueryResultCache queryResultCache = new QueryResultCache(Duration.ofSeconds(300), now::get);
        AtomicInteger embeddingCalls = new AtomicInteger();
        AtomicInteger jdbcCalls = new AtomicInteger();

        when(embeddingModel.embed(anyString())).thenAnswer(invocation -> {
            embeddingCalls.incrementAndGet();
            return new float[]{0.1F, 0.2F};
        });
        when(jdbcTemplate.query(
                anyString(),
                any(PreparedStatementSetter.class),
                any(RowMapper.class)
        )).thenAnswer(invocation -> {
            jdbcCalls.incrementAndGet();
            return List.of(new Document("code: 001", Map.of("code", "001")));
        });

        ObjectionCategoryPgVectorStore store = new ObjectionCategoryPgVectorStore(
                embeddingModel,
                jdbcTemplate,
                queryResultCache
        );

        List<Document> first = store.similaritySearch(
                SearchRequest.builder().query("  套餐   费用  ").topK(3).build()
        );
        List<Document> second = store.similaritySearch(
                SearchRequest.builder().query("套餐 费用").topK(3).build()
        );

        CacheStatsSnapshot stats = queryResultCache.getStats(ObjectionCategoryPgVectorStore.CACHE_NAME);
        assertFalse(first.isEmpty());
        assertEquals(first, second);
        assertEquals(1, embeddingCalls.get());
        assertEquals(1, jdbcCalls.get());
        assertEquals(2, stats.requests());
        assertEquals(1, stats.hits());
        assertEquals(1, stats.misses());
    }
}
