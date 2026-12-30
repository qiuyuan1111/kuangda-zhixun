package cn.edu.cumt.campus.search.application;

import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 学生账号登录失败限流：同一学号 15 分钟内累计失败 5 次后锁定 15 分钟。
 */
@Component
public class LoginAttemptLimiter {

    static final int MAX_FAILURES = 5;
    static final Duration FAILURE_WINDOW = Duration.ofMinutes(15);
    static final Duration LOCK_DURATION = Duration.ofMinutes(15);

    private final Clock clock;
    private final ConcurrentHashMap<String, Attempt> attempts = new ConcurrentHashMap<>();

    public LoginAttemptLimiter() {
        this(Clock.systemUTC());
    }

    public LoginAttemptLimiter(Clock clock) {
        this.clock = clock;
    }

    public void checkAllowed(String studentNo) {
        String key = key(studentNo);
        Instant now = clock.instant();
        Attempt attempt = attempts.get(key);
        if (attempt == null || attempt.blockedUntil == null) {
            return;
        }
        if (now.isBefore(attempt.blockedUntil)) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "登录失败次数过多，请 15 分钟后再试");
        }
        attempts.remove(key, attempt);
    }

    public void recordFailure(String studentNo) {
        String key = key(studentNo);
        Instant now = clock.instant();
        attempts.compute(key, (k, old) -> {
            if (old == null || (old.blockedUntil != null && !now.isBefore(old.blockedUntil))
                    || old.lastFailure.plus(FAILURE_WINDOW).isBefore(now)) {
                return new Attempt(1, now, null);
            }
            int failures = old.failures + 1;
            if (failures >= MAX_FAILURES) {
                return new Attempt(failures, now, now.plus(LOCK_DURATION));
            }
            return new Attempt(failures, now, null);
        });
    }

    public void recordSuccess(String studentNo) {
        attempts.remove(key(studentNo));
    }

    public void reset() {
        attempts.clear();
    }

    private static String key(String studentNo) {
        return studentNo == null ? "" : studentNo.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private record Attempt(int failures, Instant lastFailure, Instant blockedUntil) {
    }
}