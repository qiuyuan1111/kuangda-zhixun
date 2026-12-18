package cn.edu.cumt.campus.governance.domain;

import java.time.Duration;
import java.time.Instant;

public final class HealthRulePolicy {

    private final Duration staleThreshold;

    public HealthRulePolicy(long staleThresholdSeconds) {
        if (staleThresholdSeconds <= 0) {
            throw new IllegalArgumentException("staleThresholdSeconds must be positive");
        }
        this.staleThreshold = Duration.ofSeconds(staleThresholdSeconds);
    }

    public static HealthRulePolicy defaultPolicy() {
        return new HealthRulePolicy(90);
    }

    public long staleThresholdSeconds() {
        return staleThreshold.getSeconds();
    }

    public boolean isStale(Instant lastValidAt, Instant now) {
        if (lastValidAt == null) {
            return true;
        }
        return Duration.between(lastValidAt, now).compareTo(staleThreshold) > 0;
    }
}
