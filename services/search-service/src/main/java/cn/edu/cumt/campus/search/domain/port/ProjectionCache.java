package cn.edu.cumt.campus.search.domain.port;

import java.util.Optional;

/**
 * 只读上游投影的短 TTL 缓存端口：仅缓存成功读取的值，不缓存异常。
 *
 * <p>application 层依赖本端口，不依赖具体缓存实现（PR #210 评审分层建议）；
 * 实现位于 infrastructure，由配置装配。</p>
 */
public interface ProjectionCache<K, V> {

    Optional<V> get(K key);

    void put(K key, V value);

    /** 主动失效单个条目（如热点缓存命中但监测快照已超龄）。 */
    void remove(K key);

    void clear();

    int size();
}
