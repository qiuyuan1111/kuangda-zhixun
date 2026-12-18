package cn.edu.cumt.campus.search.infrastructure.cache;

import cn.edu.cumt.campus.search.domain.port.ProjectionCache;
import cn.edu.cumt.campus.search.domain.port.ProjectionCacheFactory;
import org.springframework.stereotype.Component;

/**
 * 进程内有界 TTL 只读投影缓存的默认装配（单实例内存，多实例部署存在 TTL 窗口内不一致，见 PR #210 评审确认项）。
 */
@Component
public class InMemoryProjectionCacheFactory implements ProjectionCacheFactory {

    @Override
    public <K, V> ProjectionCache<K, V> create(long ttlMillis, int maxEntries) {
        return new TtlCache<>(ttlMillis, maxEntries);
    }
}
