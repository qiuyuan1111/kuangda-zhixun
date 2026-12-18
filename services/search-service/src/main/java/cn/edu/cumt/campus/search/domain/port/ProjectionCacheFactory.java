package cn.edu.cumt.campus.search.domain.port;

/**
 * 只读投影缓存工厂端口：由 application 按配置的 TTL/容量向基础设施申请缓存实例。
 */
public interface ProjectionCacheFactory {

    <K, V> ProjectionCache<K, V> create(long ttlMillis, int maxEntries);
}
