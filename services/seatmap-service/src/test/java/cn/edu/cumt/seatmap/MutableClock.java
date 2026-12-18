package cn.edu.cumt.seatmap;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;

public final class MutableClock extends Clock {
    private final AtomicReference<Instant> instant;
    private final ZoneId zone;

    public MutableClock(Instant instant) {
        this(instant, ZoneOffset.UTC);
    }

    public MutableClock(Instant instant, ZoneId zone) {
        this.instant = new AtomicReference<>(Objects.requireNonNull(instant));
        this.zone = Objects.requireNonNull(zone);
    }

    public void set(Instant next) {
        instant.set(Objects.requireNonNull(next));
    }

    public void advance(Duration step) {
        instant.updateAndGet(current -> current.plus(step));
    }

    @Override
    public ZoneId getZone() {
        return zone;
    }

    @Override
    public Clock withZone(ZoneId next) {
        return new MutableClock(instant.get(), next);
    }

    @Override
    public Instant instant() {
        return instant.get();
    }
}
