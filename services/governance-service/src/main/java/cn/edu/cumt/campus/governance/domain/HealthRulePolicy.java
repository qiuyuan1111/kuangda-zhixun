package cn.edu.cumt.campus.governance.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 健康超时停更判定策略，支持按故障类别与来源覆盖阈值。
 */
public final class HealthRulePolicy {

    private static final long DEFAULT_STALE_THRESHOLD_SECONDS = 90L;

    private final Duration staleThreshold;
    private final Map<String, Duration> staleThresholds;

    /**
     * 创建 {@link HealthRulePolicy} 实例并注入所需依赖。
     *
     * @param staleThresholdSeconds 默认超时停更阈值（秒）
     */
    public HealthRulePolicy(long staleThresholdSeconds) {
        this(staleThresholdSeconds, Map.of());
    }

    /**
     * 创建 {@link HealthRulePolicy} 实例并注入所需依赖。
     *
     * @param staleThresholdSeconds 默认超时停更阈值（秒）
     * @param thresholdsSeconds 按来源/故障类型覆盖的超时阈值（秒）
     */
    public HealthRulePolicy(long staleThresholdSeconds, Map<String, Long> thresholdsSeconds) {
        if (staleThresholdSeconds <= 0) {
            throw new IllegalArgumentException("staleThresholdSeconds must be positive");
        }
        this.staleThreshold = Duration.ofSeconds(staleThresholdSeconds);
        Map<String, Duration> normalized = new LinkedHashMap<>();
        if (thresholdsSeconds != null) {
            for (Map.Entry<String, Long> entry : thresholdsSeconds.entrySet()) {
                if (entry.getKey() == null || entry.getKey().isBlank()
                        || entry.getValue() == null || entry.getValue() <= 0) {
                    throw new IllegalArgumentException("stale threshold rule must be positive");
                }
                normalized.put(entry.getKey(), Duration.ofSeconds(entry.getValue()));
            }
        }
        this.staleThresholds = Map.copyOf(normalized);
    }

    /**
     * 创建默认 90 秒超时停更阈值策略。
     *
     * @return 处理结果或查询结果
     */
    public static HealthRulePolicy defaultPolicy() {
        return new HealthRulePolicy(DEFAULT_STALE_THRESHOLD_SECONDS);
    }

    /**
     * 返回超时停更阈值（秒），带来源/类型参数时应用覆盖配置。
     *
     * @return 处理结果或查询结果
     */
    public long staleThresholdSeconds() {
        return staleThreshold.getSeconds();
    }

    /**
     * 返回超时停更阈值（秒），带来源/类型参数时应用覆盖配置。
     *
     * @param sourceModule 来源模块编码（A/B/E）
     * @param healthType 健康故障类型
     * @return 处理结果或查询结果
     */
    public long staleThresholdSeconds(String sourceModule, String healthType) {
        Duration override = findOverride(sourceModule, healthType);
        return override == null ? staleThreshold.getSeconds() : override.getSeconds();
    }

    /**
     * 判断最后有效时间是否已超时停更，支持按来源/故障类型覆盖阈值。
     *
     * @param lastValidAt 最后有效时间
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public boolean isStale(Instant lastValidAt, Instant now) {
        return isStale(null, null, lastValidAt, now);
    }

    /**
     * 判断最后有效时间是否已超时停更，支持按来源/故障类型覆盖阈值。
     *
     * @param sourceModule 来源模块编码（A/B/E）
     * @param healthType 健康故障类型
     * @param lastValidAt 最后有效时间
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
    public boolean isStale(String sourceModule, String healthType, Instant lastValidAt, Instant now) {
        if (lastValidAt == null) {
            return true;
        }
        Duration threshold = findOverride(sourceModule, healthType);
        if (threshold == null) {
            threshold = staleThreshold;
        }
        return Duration.between(lastValidAt, now).compareTo(threshold) > 0;
    }

    private Duration findOverride(String sourceModule, String healthType) {
        if (sourceModule != null && healthType != null) {
            Duration bySourceAndType = staleThresholds.get(sourceModule + ":" + healthType);
            if (bySourceAndType != null) {
                return bySourceAndType;
            }
        }
        if (healthType != null) {
            return staleThresholds.get(healthType);
        }
        return null;
    }
}
