package com.tao.cache;

import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;
import java.util.function.Supplier;

@Component
public class QueryResultCache {

    public static final Duration DEFAULT_TTL = Duration.ofSeconds(300);

    private final long ttlMillis;
    private final LongSupplier currentTimeMillisSupplier;
    private final Map<String, NamedCache> namedCaches = new ConcurrentHashMap<>();

    public QueryResultCache() {
        this(DEFAULT_TTL, System::currentTimeMillis);
    }

    public QueryResultCache(Duration ttl, LongSupplier currentTimeMillisSupplier) {
        if (ttl == null || ttl.isZero() || ttl.isNegative()) {
            throw new IllegalArgumentException("ttl must be greater than zero");
        }
        this.ttlMillis = Math.max(ttl.toMillis(), 1L);
        this.currentTimeMillisSupplier = Objects.requireNonNull(
                currentTimeMillisSupplier,
                "currentTimeMillisSupplier"
        );
    }

    public <T> T get(String cacheName, String rawKey, Supplier<T> loader) {
        Objects.requireNonNull(loader, "loader");
        NamedCache namedCache = namedCaches.computeIfAbsent(
                normalizeCacheName(cacheName),
                ignored -> new NamedCache()
        );
        namedCache.requests.incrementAndGet();

        String normalizedKey = normalizeKey(rawKey);
        AtomicBoolean hit = new AtomicBoolean(false);

        try {
            CacheEntry entry = namedCache.entries.compute(normalizedKey, (ignored, existing) -> {
                long now = currentTimeMillisSupplier.getAsLong();
                if (existing != null && existing.expiresAtMillis() > now) {
                    hit.set(true);
                    return existing;
                }
                return new CacheEntry(loader.get(), saturatingAdd(now, ttlMillis));
            });

            if (hit.get()) {
                namedCache.hits.incrementAndGet();
            } else {
                namedCache.misses.incrementAndGet();
            }

            @SuppressWarnings("unchecked")
            T value = (T) entry.value();
            return value;
        } catch (RuntimeException | Error ex) {
            if (!hit.get()) {
                namedCache.misses.incrementAndGet();
            }
            throw ex;
        }
    }

    public CacheStatsSnapshot getStats(String cacheName) {
        NamedCache namedCache = namedCaches.get(normalizeCacheName(cacheName));
        if (namedCache == null) {
            return CacheStatsSnapshot.empty();
        }
        long requests = namedCache.requests.get();
        long hits = namedCache.hits.get();
        long misses = namedCache.misses.get();
        double hitRate = requests == 0 ? 0D : (double) hits / requests;
        return new CacheStatsSnapshot(requests, hits, misses, hitRate);
    }

    public void clear(String cacheName) {
        namedCaches.remove(normalizeCacheName(cacheName));
    }

    public void clearAll() {
        namedCaches.clear();
    }

    public String normalizeKey(String rawKey) {
        if (rawKey == null) {
            return "";
        }
        return rawKey.trim().replaceAll("\\s+", " ");
    }

    private String normalizeCacheName(String cacheName) {
        String normalized = normalizeKey(cacheName);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("cacheName must not be blank");
        }
        return normalized;
    }

    private static long saturatingAdd(long left, long right) {
        if (right > 0 && left > Long.MAX_VALUE - right) {
            return Long.MAX_VALUE;
        }
        return left + right;
    }

    private record CacheEntry(Object value, long expiresAtMillis) {
    }

    private static final class NamedCache {

        private final Map<String, CacheEntry> entries = new ConcurrentHashMap<>();
        private final AtomicLong requests = new AtomicLong();
        private final AtomicLong hits = new AtomicLong();
        private final AtomicLong misses = new AtomicLong();
    }
}
