package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailPage.InvalidType;
import cn.edu.cumt.seatmap.application.DetailPage.Room;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader.Resources;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import cn.edu.cumt.seatmap.domain.SeatObservation.State;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.dao.DataAccessResourceFailureException;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class DetailSnapshotReaderTest {
    private static final Instant NOW = Instant.parse("2026-12-16T02:10:00Z");
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-ref", true);
    private static final RoomEligibility SLOT = new RoomEligibility("R", LocalDate.parse("2026-12-16"), "S1",
            "1-2", "AVAILABLE", null, "N", "RULE", OffsetDateTime.parse("2026-12-16T02:00:00Z"),
            OffsetDateTime.parse("2026-12-16T03:00:00Z"));
    private static final PublishedLayout LAYOUT = new PublishedLayout("R", 2, 1, 1, 1, NOW.minusSeconds(3600),
            List.of(new Position("internal", 1, 1, BigDecimal.ONE, BigDecimal.ZERO)));
    private static final Room ROOM = new Room(null, null, null);
    private Map<String, SeatObservation> rows = Map.of();
    private Resources resources = new Resources(ROOM, false, Optional.of(LAYOUT));
    private int issued;
    private int reads;
    private int catalogCalls;
    private boolean storeWorks = true;
    private PageSnapshot saved;

    private SeatMapQuery.Result read(Instant now) {
        var reader = new DetailSnapshotReader((eligible, trace) -> {
            catalogCalls++;
            return resources;
        }, layout -> {
            reads++;
            return rows;
        }, (id, student, eligible, version, positions, snapshot, remaining) -> {
            issued++;
            assertThat(positions.values()).containsExactly("internal");
            assertThat(version).isEqualTo(2);
            saved = snapshot;
            return storeWorks;
        }, Clock.fixed(now, ZoneOffset.UTC));
        return reader.read(STUDENT, SLOT, new SeatMapQuery.Recommendation("rec", "tide", "floor"), UUID.randomUUID());
    }

    @ParameterizedTest
    @EnumSource(State.class)
    void sameVersionDoesNotReclassifyBOrOverrideE(State state) {
        rows = Map.of("internal", new SeatObservation(state, "LIVE", NOW, true, null, null, true));
        var page = (DetailPage) read(NOW);
        assertThat(page.detail().highlightFlag()).isFalse();
        assertThat(page.detail().seats().getFirst().displayState().name()).isEqualTo(state.name());
        assertThat(page.detail().seats().getFirst().restricted()).isTrue();
        assertThat(page.detail().latestCaptureTime().toInstant()).isEqualTo(NOW);
        String seatKey = page.detail().seats().getFirst().seatKey();
        assertThat(saved.source()).isEqualTo(DetailPage.Source.LIVE);
        assertThat(saved.latestCaptureTime().toInstant()).isEqualTo(NOW);
        assertThat(saved.invalid()).isNull();
        assertThat(saved.seats()).containsOnlyKeys(seatKey);
        assertThat(saved.seats().get(seatKey).displayState().name()).isEqualTo(state.name());
        assertThat(saved.seats().get(seatKey).restricted()).isTrue();
    }

    @Test
    void boundaryUsesOriginalCaptureEvenOnRepeatedReads() {
        rows = Map.of("internal", new SeatObservation(State.FREE, "SIMULATED", NOW, true, null, null, false));
        var atLimit = ((DetailPage) read(NOW.plusSeconds(90))).detail();
        var expired = ((DetailPage) read(NOW.plusSeconds(90).plusMillis(1))).detail();
        assertThat(atLimit.seats().getFirst().displayState()).isEqualTo(DisplayState.FREE);
        assertThat(atLimit.invalid()).isNull();
        assertThat(expired.seats().getFirst().displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(expired.invalid().type()).isEqualTo(InvalidType.STALE);
        assertThat(expired.invalid().since().toInstant()).isEqualTo(NOW.plusSeconds(90));
        assertThat(expired.latestCaptureTime()).isEqualTo(atLimit.latestCaptureTime());
    }

    @Test
    void invalidAndRecoveryNeedANewValidFrame() {
        rows = Map.of("internal", new SeatObservation(State.FREE, "LIVE", NOW, true,
                "STREAM_LOST", NOW.plusSeconds(1), null));
        var lost = ((DetailPage) read(NOW.plusSeconds(2))).detail();
        assertThat(lost.invalid().type()).isEqualTo(InvalidType.STREAM_LOST);
        assertThat(lost.seats().getFirst().displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(saved.invalid().type()).isEqualTo(InvalidType.STREAM_LOST);
        assertThat(saved.seats().get(lost.seats().getFirst().seatKey()).displayState())
                .isEqualTo(DisplayState.UNCONFIRMED);
        rows = Map.of("internal", new SeatObservation(State.FREE, "LIVE", NOW, true, null, NOW.plusSeconds(3), null));
        var recovered = ((DetailPage) read(NOW.plusSeconds(4))).detail();
        assertThat(recovered.seats().getFirst().displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(recovered.invalid()).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"2026-12-16T01:59:59Z", "2026-12-16T02:10:01Z"})
    void ignoresForeignSlotAndFutureCapture(String capture) {
        rows = Map.of("internal", new SeatObservation(State.FREE, "LIVE", Instant.parse(capture),
                true, null, null, null));
        var detail = ((DetailPage) read(NOW)).detail();
        assertThat(detail.seats().getFirst().displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(detail.latestCaptureTime()).isNull();
        assertThat(detail.source()).isNull();
        assertThat(detail.invalid()).isNull();
    }

    @Test
    void noObservationStillHasAnAnonymousSeat() {
        var detail = ((DetailPage) read(NOW.minusSeconds(900))).detail();
        assertThat(detail.seats().getFirst().displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(detail.seats().getFirst().restricted()).isNull();
        assertThat(detail.seats().getFirst().seatKey()).doesNotContain("internal");
        assertThat(detail.source()).isNull();
    }

    @Test
    void missingLayoutOrClosureNeverReadsProjectionOrCreatesKeys() {
        resources = new Resources(ROOM, false, Optional.empty());
        assertThat(read(NOW)).isEqualTo(Denial.LAYOUT_NOT_FOUND);
        resources = new Resources(ROOM, true, Optional.of(LAYOUT));
        assertThat(read(NOW)).isEqualTo(Denial.ROOM_UNAVAILABLE);
        assertThat(reads).isZero();
        assertThat(issued).isZero();
    }

    @Test
    void rechecksExpiryBeforeIssuingPage() {
        assertThat(read(SLOT.validTo().toInstant())).isEqualTo(Denial.ROOM_UNAVAILABLE);
        assertThat(catalogCalls).isZero();
        assertThat(issued).isZero();
    }

    @Test
    void unavailableRedisDoesNotReturnAnUnresolvablePage() {
        storeWorks = false;
        assertThat(read(NOW)).isEqualTo(Denial.DEPENDENCY_UNAVAILABLE);
        var broken = new DetailSnapshotReader((slot, trace) -> resources, layout -> rows,
                (id, actor, slot, version, positions, snapshot, remaining) -> {
                    throw new DataAccessResourceFailureException("test");
                }, Clock.fixed(NOW, ZoneOffset.UTC));
        assertThat(broken.read(STUDENT, SLOT, null, UUID.randomUUID())).isEqualTo(Denial.DEPENDENCY_UNAVAILABLE);
    }
    @Test
    void refreshedClockAfterProjectionMarksCrossedLimitExpired() {
        Instant capture = NOW;
        var clock = new MutableTestClock(NOW.plusSeconds(90).minusMillis(100));
        rows = Map.of("internal", new SeatObservation(State.FREE, "LIVE", capture, true, null, null, false));
        var reader = reader(clock, () -> clock.set(NOW.plusSeconds(90).plusMillis(200)));
        var detail = ((DetailPage) reader.read(STUDENT, SLOT, null, UUID.randomUUID())).detail();
        assertThat(detail.seats().getFirst().displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(detail.invalid()).isNotNull();
        assertThat(detail.invalid().type()).isEqualTo(InvalidType.STALE);
        assertThat(detail.invalid().since().toInstant()).isEqualTo(capture.plusSeconds(90));
    }

    @Test
    void refreshedClockAfterProjectionAcceptsFrameWrittenDuringQuery() {
        Instant newFrame = NOW.plusSeconds(1);
        var clock = new MutableTestClock(NOW);
        rows = Map.of("internal", new SeatObservation(State.FREE, "LIVE", newFrame, true, null, null, false));
        var reader = reader(clock, () -> clock.set(NOW.plusSeconds(2)));
        var detail = ((DetailPage) reader.read(STUDENT, SLOT, null, UUID.randomUUID())).detail();
        assertThat(detail.seats().getFirst().displayState()).isEqualTo(DisplayState.FREE);
        assertThat(detail.latestCaptureTime().toInstant()).isEqualTo(newFrame);
        assertThat(detail.source().name()).isEqualTo("LIVE");
        assertThat(detail.invalid()).isNull();
    }

    @Test
    void rechecksSlotExpiryAfterProjectionRead() {
        var clock = new MutableTestClock(NOW);
        rows = Map.of("internal", new SeatObservation(State.FREE, "LIVE", NOW, true, null, null, false));
        var reader = reader(clock, () -> clock.set(SLOT.validTo().toInstant()));
        assertThat(reader.read(STUDENT, SLOT, null, UUID.randomUUID())).isEqualTo(Denial.ROOM_UNAVAILABLE);
        assertThat(issued).isZero();
    }

    private DetailSnapshotReader reader(Clock clock, Runnable duringProjection) {
        return new DetailSnapshotReader((eligible, trace) -> {
            catalogCalls++;
            return resources;
        }, layout -> {
            reads++;
            duringProjection.run();
            return rows;
        }, (id, student, eligible, version, positions, snapshot, remaining) -> {
            issued++;
            assertThat(positions.values()).containsExactly("internal");
            assertThat(version).isEqualTo(2);
            return storeWorks;
        }, clock);
    }

    private static final class MutableTestClock extends Clock {
        private Instant current;

        MutableTestClock(Instant start) {
            this.current = start;
        }

        void set(Instant value) {
            this.current = value;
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
            return current;
        }
    }

}
