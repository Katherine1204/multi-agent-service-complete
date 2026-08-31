package com.tao.cache;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;

class QueryResultCacheTest {

    @Test
    void shouldMissThenHitThenMissAgainAfterTtlWithoutSleeping() {
        AtomicLong now = new AtomicLong(0L);
        QueryResultCache cache = new QueryResultCache(Duration.ofSeconds(300), now::get);
        AtomicInteger loadCount = new AtomicInteger();

        String first = cache.get("ttl-test", "  热门   问题  ", () -> "value-" + loadCount.incrementAndGet());
        now.addAndGet(299_000L);
        String second = cache.get("ttl-test", "热门 问题", () -> "value-" + loadCount.incrementAndGet());
        now.addAndGet(2_000L);
        String third = cache.get("ttl-test", "热门    问题", () -> "value-" + loadCount.incrementAndGet());

        CacheStatsSnapshot stats = cache.getStats("ttl-test");

        assertEquals("value-1", first);
        assertEquals("value-1", second);
        assertEquals("value-2", third);
        assertEquals(2, loadCount.get());
        assertEquals(3, stats.requests());
        assertEquals(1, stats.hits());
        assertEquals(2, stats.misses());
        assertEquals(1D / 3D, stats.hitRate(), 0.0001D);
    }
}
