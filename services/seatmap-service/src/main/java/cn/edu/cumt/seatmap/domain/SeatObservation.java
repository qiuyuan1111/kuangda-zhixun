package cn.edu.cumt.seatmap.domain;

import java.time.Duration;
import java.time.Instant;

/** 已按布局版本隔离的 D2 行。E 的限制不改变 B 的业务四态。 */
public record SeatObservation(State state, String source, Instant lastValid, boolean valid,
                              String invalidType, Instant signalAt, Boolean restricted) {
    public enum State { FREE, OCCUPIED, RESERVED_BY_ITEM, UNCONFIRMED }
    private static final Duration MAX_AGE = Duration.ofSeconds(90);

    public boolean observedIn(RoomEligibility slot, Instant now) {
        return lastValid != null && !lastValid.isBefore(slot.validFrom().toInstant())
                && lastValid.isBefore(slot.validTo().toInstant()) && !lastValid.isAfter(now);
    }

    public State visibleState(RoomEligibility slot, Instant now) {
        if (!observedIn(slot, now) || !valid || invalidType != null || expired(now)
                || (signalAt != null && !lastValid.isAfter(signalAt))) {
            return State.UNCONFIRMED;
        }
        return state;
    }

    public boolean expired(Instant now) {
        return lastValid != null && now.isAfter(expiresAt());
    }

    public Instant expiresAt() {
        return lastValid.plus(MAX_AGE);
    }
}
