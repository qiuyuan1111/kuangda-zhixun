package cn.edu.cumt.campus.search.infrastructure.cache;

import cn.edu.cumt.campus.search.domain.port.ProjectionCache;

import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 进程内有界 TTL 只读投影缓存：仅缓存成功读取的上游只读投影，不缓存异常。
 * ttlMillis &lt;= 0 表示禁用。条目数超过上限时清理过期条目，仍超限则整体清空（保证内存有界）。
 */
public final class TtlCache<K, V> implements ProjectionCache<K, V> {

    private record Entry<V>(V value, long expiresAtNanos) {
    }

    private final long ttlNanos;
    private final int maxEntries;
    private final ConcurrentHashMap<K, Entry<V>> entries = new ConcurrentHashMap<>();

    public TtlCache(long ttlMillis, int maxEntries) {
        this.ttlNanos = ttlMillis <= 0 ? 0L : ttlMillis * 1_000_000L;
        this.maxEntries = Math.max(16, maxEntries);
    }

    public Optional<V> get(K key) {
        if (ttlNanos <= 0 || key == null) {
            return Optional.empty();
        }
        Entry<V> entry = entries.get(key);
        if (entry == null) {
            return Optional.empty();
        }
        if (System.nanoTime() - entry.expiresAtNanos() >= 0) {
            entries.remove(key, entry);
            return Optional.empty();
        }
        return Optional.ofNullable(entry.value());
    }

    public void put(K key, V value) {
        if (ttlNanos <= 0 || key == null || value == null) {
            return;
        }
        if (entries.size() >= maxEntries) {
            evictExpired();
            if (entries.size() >= maxEntries) {
                entries.clear();
            }
        }
        entries.put(key, new Entry<>(value, System.nanoTime() + ttlNanos));
    }

    @Override
    public void remove(K key) {
        if (key != null) {
            entries.remove(key);
        }
    }

    public void clear() {
        entries.clear();
    }

    public int size() {
        return entries.size();
    }

    private void evictExpired() {
        long now = System.nanoTime();
        entries.entrySet().removeIf(e -> now - e.getValue().expiresAtNanos() >= 0);
    }
}
