package cn.edu.cumt.campus.search.domain.policy;

import cn.edu.cumt.campus.search.domain.model.MonitorFrame;
import cn.edu.cumt.campus.search.domain.model.RestrictionItem;
import cn.edu.cumt.campus.search.domain.model.RestrictionSnapshot;
import cn.edu.cumt.campus.search.domain.model.SeatEvaluation;
import cn.edu.cumt.campus.search.domain.model.SeatState;
import cn.edu.cumt.campus.search.domain.model.StaleState;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

class SeatAvailabilityPolicyTest {

    private static final Instant NOW = Instant.parse("2026-12-17T02:00:00Z");
    private static final Duration T = Duration.ofSeconds(90);

    private static MonitorFrame frame(Instant capture, List<SeatState> seats) {
        return new MonitorFrame("J1-305", 3, capture, seats);
    }

    private static List<SeatState> seats(SeatState... states) {
        return List.of(states);
    }

    @Test
    void countsOnlyValidAvailableAndUnrestrictedSeats() {
        MonitorFrame f = frame(NOW.minusSeconds(10), seats(
                new SeatState("P1", SeatState.AVAILABLE, true),
                new SeatState("P2", SeatState.AVAILABLE, true),
                new SeatState("P3", SeatState.OCCUPIED, true),
                new SeatState("P4", SeatState.AVAILABLE, false),
                new SeatState("P5", SeatState.RESERVED_BY_ITEM, true),
                new SeatState("P6", SeatState.UNKNOWN, false)
        ));
        RestrictionSnapshot r = new RestrictionSnapshot("J1-305", 3, 7,
                List.of(new RestrictionItem("P2", true, "EXAM")));
        SeatEvaluation ev = SeatAvailabilityPolicy.evaluate(f, r, false, NOW, T);
        assertEquals(1, ev.recommendableFree());
        assertEquals(StaleState.FRESH, ev.stale());
        assertNotNull(ev.latestCaptureTime());
    }

    @Test
    void expiredMonitorIsNullAndExpired() {
        MonitorFrame f = frame(NOW.minusSeconds(91), seats(new SeatState("P1", SeatState.AVAILABLE, true)));
        SeatEvaluation ev = SeatAvailabilityPolicy.evaluate(f, new RestrictionSnapshot("J1-305", 3, 1, List.of()), false, NOW, T);
        assertNull(ev.recommendableFree());
        assertEquals(StaleState.EXPIRED, ev.stale());
    }

    @Test
    void missingMonitorIsUnknownAndNull() {
        SeatEvaluation ev = SeatAvailabilityPolicy.evaluate(null, null, false, NOW, T);
        assertNull(ev.recommendableFree());
        assertEquals(StaleState.UNKNOWN, ev.stale());
        assertNull(ev.latestCaptureTime());
    }

    @Test
    void allInvalidSeatsAreExpired() {
        MonitorFrame f = frame(NOW.minusSeconds(5), seats(
                new SeatState("P1", SeatState.UNKNOWN, false),
                new SeatState("P2", SeatState.AVAILABLE, false)
        ));
        SeatEvaluation ev = SeatAvailabilityPolicy.evaluate(f, new RestrictionSnapshot("J1-305", 3, 1, List.of()), false, NOW, T);
        assertNull(ev.recommendableFree());
        assertEquals(StaleState.EXPIRED, ev.stale());
    }

    @Test
    void missingOrUnavailableRestrictionMeansUnknownNotZero() {
        MonitorFrame f = frame(NOW.minusSeconds(5), seats(new SeatState("P1", SeatState.AVAILABLE, true)));
        SeatEvaluation unavailable = SeatAvailabilityPolicy.evaluate(f, null, true, NOW, T);
        assertNull(unavailable.recommendableFree());
        assertEquals(StaleState.UNKNOWN, unavailable.stale());
        assertNotNull(unavailable.latestCaptureTime());

        SeatEvaluation mismatch = SeatAvailabilityPolicy.evaluate(f,
                new RestrictionSnapshot("J1-305", 2, 1, List.of()), false, NOW, T);
        assertNull(mismatch.recommendableFree());
        assertEquals(StaleState.UNKNOWN, mismatch.stale());
    }

    @Test
    void zeroAvailableSeatsIsRealZeroNotUnknown() {
        MonitorFrame f = frame(NOW.minusSeconds(5), seats(
                new SeatState("P1", SeatState.OCCUPIED, true),
                new SeatState("P2", SeatState.RESERVED_BY_ITEM, true)
        ));
        SeatEvaluation ev = SeatAvailabilityPolicy.evaluate(f, new RestrictionSnapshot("J1-305", 3, 1, List.of()), false, NOW, T);
        assertEquals(0, ev.recommendableFree());
        assertEquals(StaleState.FRESH, ev.stale());
        assertFalse(ev.stale() == StaleState.UNKNOWN);
    }

    @Test
    void validFrameWithOnlyUnknownSeatStatesIsUnknownNotNullZero() {
        MonitorFrame f = frame(NOW.minusSeconds(5), seats(
                new SeatState("P1", SeatState.UNKNOWN, true),
                new SeatState("P2", SeatState.UNKNOWN, true)
        ));
        SeatEvaluation ev = SeatAvailabilityPolicy.evaluate(f, new RestrictionSnapshot("J1-305", 3, 1, List.of()), false, NOW, T);
        assertNull(ev.recommendableFree());
        assertEquals(StaleState.UNKNOWN, ev.stale());
        assertEquals("SEAT_STATE_UNKNOWN", ev.reason());
        assertNotNull(ev.latestCaptureTime());
    }
}
