package cn.edu.cumt.seatmap.application;

import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Store;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.InvalidType;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.MonitorInvalid;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.RestrictionChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import cn.edu.cumt.seatmap.domain.RestrictionSnapshot;
import cn.edu.cumt.seatmap.domain.SeatSnapshot;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class ProjectionSyncServiceTest {
    private static final Instant NOW = Instant.parse("2026-12-16T02:00:00Z");
    private static final UUID EVENT = UUID.fromString("550e8400-e29b-41d4-a716-000000000001");
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");

    private final List<String> calls = new ArrayList<>();
    private final List<String> invalidated = new ArrayList<>();
    private final List<List<String>> invalidatedDuringStore = new ArrayList<>();
    private Outcome storeOutcome = Outcome.APPLIED;
    private boolean staleLayout;
    private PublishedLayout fetched = layout(2);
    private RuntimeException fetchFailure;
    private final Store store = new Store() {
        @Override
        public Outcome applyFrame(SeatFrame frame) {
            calls.add("frame:" + frame.layoutVersion());
            return storeOutcome;
        }

        @Override
        public Outcome applyInvalid(MonitorInvalid invalid) {
            calls.add("invalid:" + invalid.type());
            return storeOutcome;
        }

        @Override
        public Outcome applyLayoutChanged(LayoutChanged event, PublishedLayout layout) {
            calls.add("layout:" + layout.version());
            invalidatedDuringStore.add(List.copyOf(invalidated));
            return storeOutcome;
        }

        @Override
        public Outcome applyRestrictionChanged(RestrictionChanged event, RestrictionSnapshot snapshot) {
            calls.add("restriction:" + snapshot.snapshotVersion());
            return storeOutcome;
        }

        @Override
        public Outcome reconcileLatest(SeatSnapshot snapshot) {
            calls.add("latest:" + snapshot.layoutVersion());
            return storeOutcome;
        }

        @Override
        public boolean isLayoutStale(String roomId, long layoutVersion) {
            calls.add("stale:" + roomId + ":" + layoutVersion);
            return staleLayout;
        }
    };
    private SeatSnapshot snapshot;
    private RuntimeException latestFailure;
    private RestrictionSnapshot restrictionSnapshot;
    private RuntimeException restrictionFailure;
    private int restrictionFetches;

    private ProjectionSyncService service() {
        return new ProjectionSyncService((roomId, version, traceId) -> {
            if (fetchFailure != null) {
                throw fetchFailure;
            }
            return fetched;
        }, store, invalidated::add, (roomId, traceId) -> {
            if (latestFailure != null) {
                throw latestFailure;
            }
            return snapshot;
        }, (roomId, version, traceId) -> {
            restrictionFetches++;
            if (restrictionFailure != null) {
                throw restrictionFailure;
            }
            return restrictionSnapshot;
        });
    }

    @Test
    void replayFrameIsRejectedWithoutTouchingRealtimeProjection() {
        var replay = frame(Source.REPLAY, "R", 2);
        assertThat(service().handle(replay)).isEqualTo(Outcome.UNSUPPORTED_SOURCE);
        assertThat(calls).isEmpty();
    }

    @Test
    void realtimeFrameAndInvalidEventUseStore() {
        assertThat(service().handle(frame(Source.LIVE, "R", 2))).isEqualTo(Outcome.APPLIED);
        assertThat(service().handle(invalid("R", null))).isEqualTo(Outcome.APPLIED);
        assertThat(calls).containsExactly("frame:2", "invalid:STREAM_LOST");
    }

    @Test
    void layoutChangedFetchesOutsideStoreAndInvalidatesCacheAfterCommit() {
        var result = service().handle(changed("R", 2));
        assertThat(result).isEqualTo(Outcome.APPLIED);
        assertThat(calls).containsExactly("stale:R:2", "layout:2");
        assertThat(invalidatedDuringStore).containsExactly(List.of());
        assertThat(invalidated).containsExactly("R");
    }

    @Test
    void staleLayoutChangedIsAcknowledgedWithoutFetchOrCacheInvalidation() {
        staleLayout = true;
        assertThat(service().handle(changed("R", 1))).isEqualTo(Outcome.STALE);
        assertThat(calls).containsExactly("stale:R:1");
        assertThat(invalidated).isEmpty();
    }

    @Test
    void missingOrUnavailableLayoutNeverCallsStoreAndInvalidatesCache() {
        fetched = null;
        assertThat(service().handle(changed("R", 2))).isEqualTo(Outcome.LAYOUT_MISSING);
        assertThat(calls).containsExactly("stale:R:2");
        assertThat(invalidated).containsExactly("R");

        fetched = layout(2);
        fetchFailure = new DataAccessResourceFailureException("private upstream detail");
        assertThat(service().handle(changed("R", 2))).isEqualTo(Outcome.DEPENDENCY_UNAVAILABLE);
        assertThat(calls).containsExactly("stale:R:2", "stale:R:2");
        assertThat(invalidated).containsExactly("R", "R");
    }

    @Test
    void invalidatesCacheEvenWhenStoreFailsAfterCommitAttempt() {
        storeOutcome = null;
        var failingStore = new Store() {
            @Override
            public Outcome applyFrame(SeatFrame frame) {
                return Outcome.APPLIED;
            }

            @Override
            public Outcome applyInvalid(MonitorInvalid invalid) {
                return Outcome.APPLIED;
            }

            @Override
            public Outcome applyLayoutChanged(LayoutChanged event, PublishedLayout layout) {
                throw new IllegalStateException("transaction failed");
            }

            @Override
            public Outcome applyRestrictionChanged(RestrictionChanged event, RestrictionSnapshot snapshot) {
                return Outcome.APPLIED;
            }

            @Override
            public Outcome reconcileLatest(SeatSnapshot snapshot) {
                return Outcome.APPLIED;
            }

            @Override
            public boolean isLayoutStale(String roomId, long layoutVersion) {
                return false;
            }
        };
        var service = new ProjectionSyncService((roomId, version, traceId) -> fetched, failingStore,
                invalidated::add, null);
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> service.handle(changed("R", 2)))
                .isInstanceOf(IllegalStateException.class);
        assertThat(invalidated).containsExactly("R");
    }

    @Test
    void reconcileLatestUsesSnapshotOrReportsUnavailable() {
        snapshot = new SeatSnapshot("R", 2, "CAM1", "S1", NOW, NOW.plusSeconds(1), Source.LIVE, "v1",
                List.of(new SeatUpdate("P1", SeatState.AVAILABLE, true)));
        assertThat(service().reconcileLatest("R", TRACE)).isEqualTo(Outcome.APPLIED);
        assertThat(calls).containsExactly("latest:2");

        snapshot = null;
        assertThat(service().reconcileLatest("R", TRACE)).isEqualTo(Outcome.NO_SNAPSHOT);
        latestFailure = new DataAccessResourceFailureException("private");
        snapshot = layoutSnapshot();
        assertThat(service().reconcileLatest("R", TRACE)).isEqualTo(Outcome.DEPENDENCY_UNAVAILABLE);
        assertThat(new ProjectionSyncService((roomId, version, traceId) -> fetched, store, invalidated::add)
                .reconcileLatest("R", TRACE)).isEqualTo(Outcome.DEPENDENCY_UNAVAILABLE);
    }

    private static SeatSnapshot layoutSnapshot() {
        return new SeatSnapshot("R", 2, "CAM1", "S1", NOW, NOW.plusSeconds(1), Source.LIVE, "v1",
                List.of(new SeatUpdate("P1", SeatState.AVAILABLE, true)));
    }

    @Test
    void fetchedLayoutMustMatchEventScope() {
        fetched = layout(2);
        assertThat(service().handle(changed("other", 2))).isEqualTo(Outcome.VERSION_MISMATCH);
        assertThat(service().handle(changed("R", 3))).isEqualTo(Outcome.VERSION_MISMATCH);
        assertThat(calls).containsExactly("stale:other:2", "stale:R:3");
    }

    @Test
    void restrictionChangedFetchesSnapshotThenApplies() {
        restrictionSnapshot = new RestrictionSnapshot("R", 2, 5, NOW,
                List.of(new RestrictionSnapshot.Item("P1", true, NOW)));
        assertThat(service().handle(restriction("R", 2, "P1", true, 5))).isEqualTo(Outcome.APPLIED);
        assertThat(calls).containsExactly("stale:R:2", "restriction:5");
        assertThat(restrictionFetches).isOne();
        assertThat(invalidated).isEmpty();
    }

    @Test
    void staleRestrictionChangedIsAcknowledgedWithoutFetchOrStore() {
        staleLayout = true;
        assertThat(service().handle(restriction("R", 2, "P1", true, 5))).isEqualTo(Outcome.STALE);
        assertThat(calls).containsExactly("stale:R:2");
        assertThat(restrictionFetches).isZero();
        assertThat(invalidated).isEmpty();
    }

    @Test
    void unavailableRestrictionSourceSnapshotOrFetchFailsClosed() {
        var withoutSource = new ProjectionSyncService((roomId, version, traceId) -> fetched, store,
                invalidated::add, null, null);
        assertThat(withoutSource.handle(restriction("R", 2, "P1", true, 5)))
                .isEqualTo(Outcome.DEPENDENCY_UNAVAILABLE);
        assertThat(restrictionFetches).isZero();

        restrictionFailure = new DataAccessResourceFailureException("private upstream detail");
        assertThat(service().handle(restriction("R", 2, "P1", true, 5)))
                .isEqualTo(Outcome.DEPENDENCY_UNAVAILABLE);

        restrictionFailure = null;
        restrictionSnapshot = null;
        assertThat(service().handle(restriction("R", 2, "P1", true, 5)))
                .isEqualTo(Outcome.DEPENDENCY_UNAVAILABLE);
        assertThat(calls).containsExactly("stale:R:2", "stale:R:2", "stale:R:2");
        assertThat(calls).doesNotContain("restriction:5");
    }

    @Test
    void restrictionSnapshotScopeWatermarkAndStateMustAlignWithEvent() {
        restrictionSnapshot = new RestrictionSnapshot("other", 2, 5, NOW, List.of());
        assertThat(service().handle(restriction("R", 2, "P1", true, 5))).isEqualTo(Outcome.VERSION_MISMATCH);
        restrictionSnapshot = new RestrictionSnapshot("R", 3, 5, NOW, List.of());
        assertThat(service().handle(restriction("R", 2, "P1", true, 5))).isEqualTo(Outcome.VERSION_MISMATCH);
        restrictionSnapshot = new RestrictionSnapshot("R", 2, 4, NOW,
                List.of(new RestrictionSnapshot.Item("P1", true, NOW)));
        assertThat(service().handle(restriction("R", 2, "P1", true, 5))).isEqualTo(Outcome.VERSION_MISMATCH);
        restrictionSnapshot = new RestrictionSnapshot("R", 2, 5, NOW,
                List.of(new RestrictionSnapshot.Item("P1", false, NOW)));
        assertThat(service().handle(restriction("R", 2, "P1", true, 5))).isEqualTo(Outcome.VERSION_MISMATCH);
        restrictionSnapshot = new RestrictionSnapshot("R", 2, 5, NOW,
                List.of(new RestrictionSnapshot.Item("P1", true, NOW)));
        assertThat(service().handle(restriction("R", 2, "P1", false, 5))).isEqualTo(Outcome.VERSION_MISMATCH);
        assertThat(calls.stream().filter(call -> call.startsWith("restriction:"))).isEmpty();

        restrictionSnapshot = new RestrictionSnapshot("R", 2, 5, NOW, List.of());
        assertThat(service().handle(restriction("R", 2, "P1", false, 5))).isEqualTo(Outcome.APPLIED);
        restrictionSnapshot = new RestrictionSnapshot("R", 2, 5, NOW,
                List.of(new RestrictionSnapshot.Item("P1", true, NOW)));
        assertThat(service().handle(restriction("R", 2, "P1", true, 4))).isEqualTo(Outcome.APPLIED);
        assertThat(calls.stream().filter(call -> call.startsWith("restriction:")))
                .containsExactly("restriction:5", "restriction:5");
    }

    private static PublishedLayout layout(long version) {
        return new PublishedLayout("R", version, 1, 1, 1, NOW.minusSeconds(60),
                List.of(new Position("P1", 1, 1, BigDecimal.ONE, BigDecimal.ZERO)));
    }

    private static LayoutChanged changed(String room, long version) {
        return new LayoutChanged(EVENT, "layout.changed", 1, "A", "R", version, NOW, TRACE, room, version);
    }

    private static MonitorInvalid invalid(String room, Instant recoveredAt) {
        return new MonitorInvalid(EVENT, "monitor.invalid", 1, "B", "R:CAM1", 2, NOW, TRACE,
                room, "CAM1", InvalidType.STREAM_LOST, null, NOW.minusSeconds(1), recoveredAt);
    }

    private static RestrictionChanged restriction(String room, long layoutVersion, String posId,
                                                  boolean restricted, long snapshotVersion) {
        return new RestrictionChanged(EVENT, "restriction.changed", 1, "E", "R001:2:P1", 2, NOW, TRACE,
                room, posId, layoutVersion, restricted, "DAMAGED",
                restricted ? NOW.minusSeconds(5) : null, restricted ? null : NOW.minusSeconds(1),
                "T001", snapshotVersion);
    }

    private static SeatFrame frame(Source source, String room, long version) {
        return new SeatFrame(EVENT, "seat.state.published", 1, "B", "R:CAM1", 2, NOW, TRACE,
                room, version, "CAM1", "S1", NOW.minusSeconds(2), NOW.minusSeconds(1), source, "v1",
                List.of(new SeatUpdate("P1", SeatState.AVAILABLE, true)));
    }
}
