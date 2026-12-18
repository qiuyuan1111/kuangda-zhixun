package cn.edu.cumt.campus.search.infrastructure.security;

import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import org.springframework.stereotype.Component;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单用户滑动窗口限流（默认 20 次/秒，42901）。
 */
@Component
public class UserRateLimiter {

    private static final int MAX_TRACKED_USERS = 10_000;

    private final SearchProperties properties;
    private final Map<String, Deque<Long>> windows = new ConcurrentHashMap<>();

    public UserRateLimiter(SearchProperties properties) {
        this.properties = properties;
    }

    public boolean tryAcquire(String userId) {
        int limit = properties.getRateLimit().getPerSecond();
        if (limit <= 0 || userId == null) {
            return true;
        }
        if (windows.size() > MAX_TRACKED_USERS) {
            windows.clear();
        }
        Deque<Long> deque = windows.computeIfAbsent(userId, k -> new ArrayDeque<>());
        long now = System.currentTimeMillis();
        synchronized (deque) {
            while (!deque.isEmpty() && now - deque.peekFirst() >= 1000L) {
                deque.pollFirst();
            }
            if (deque.size() >= limit) {
                return false;
            }
            deque.addLast(now);
            return true;
        }
    }
}
