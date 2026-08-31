package com.tao.cache;

public record CacheStatsSnapshot(long requests, long hits, long misses, double hitRate) {

    public static CacheStatsSnapshot empty() {
        return new CacheStatsSnapshot(0L, 0L, 0L, 0D);
    }
}
