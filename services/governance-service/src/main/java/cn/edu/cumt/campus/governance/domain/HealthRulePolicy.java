package cn.edu.cumt.campus.governance.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;

public final class HealthRulePolicy {

    private final Duration staleThreshold;
    private final Map<String, Duration> staleThresholds;

    public HealthRulePolicy(long staleThresholdSeconds) {
        this(staleThresholdSeconds, Map.of());
    }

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

    public static HealthRulePolicy defaultPolicy() {
        return new HealthRulePolicy(90);
    }

    public long staleThresholdSeconds() {
        return staleThreshold.getSeconds();
    }

    public long staleThresholdSeconds(String sourceModule, String healthType) {
        Duration override = findOverride(sourceModule, healthType);
        return override == null ? staleThreshold.getSeconds() : override.getSeconds();
    }

    public boolean isStale(Instant lastValidAt, Instant now) {
        return isStale(null, null, lastValidAt, now);
    }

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
