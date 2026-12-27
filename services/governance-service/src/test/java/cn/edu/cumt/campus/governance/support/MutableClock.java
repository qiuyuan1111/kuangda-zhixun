package cn.edu.cumt.campus.governance.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;

/**
 * 测试用可变时钟：固定 UTC 时区并允许显式设置或推进当前时刻，避免测试依赖系统时间。
 */
public class MutableClock extends Clock {

    private Instant instant;

    /**
     * 创建初始时刻为 {@code initial} 的可变时钟。
     *
     * @param initial 初始 UTC 时刻
     */
    public MutableClock(Instant initial) {
        this.instant = initial;
    }

    /**
     * 设置当前时刻。
     *
     * @param instant 新的 UTC 时刻
     */
    public void setInstant(Instant instant) {
        this.instant = instant;
    }

    /**
     * 将当前时刻前进指定时长。
     *
     * @param duration 前进时长
     */
    public void advance(Duration duration) {
        this.instant = this.instant.plus(duration);
    }

    @Override
    public ZoneId getZone() {
        return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
        return this;
    }

    @Override
    public Instant instant() {
        return instant;
    }
}
