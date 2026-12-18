package cn.edu.cumt.seatmap.acceptance;

import cn.edu.cumt.seatmap.application.PageSnapshot;
import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.DetailPage.DisplayState;
import cn.edu.cumt.seatmap.application.DetailSnapshotReader;
import cn.edu.cumt.seatmap.application.ProjectionSyncService;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Recommendation;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Result;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.RoomEligibility;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import cn.edu.cumt.seatmap.infrastructure.JdbcLayoutProjection;
import cn.edu.cumt.seatmap.infrastructure.JdbcProjectionEventStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** D-05-T3 本地验收：TC-D-008 逐轮动态孪生与 TC-D-012 换版重映射。 */
class DynamicTwinAcceptanceTest {
    private static final String ROOM = "R1";
    private static final String DATE = "2026-12-16";
    private static final String SLOT = "S1";
    private static final UUID TRACE = UUID.fromString("92256538-b4d3-4b36-a5af-770db548e126");
    private static final Instant NOW = Instant.parse("2026-12-16T02:30:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final Caller STUDENT = new Caller("STUDENT", "student-ref", "session-a", true);
    private static final RoomEligibility ELIGIBLE = new RoomEligibility(ROOM, LocalDate.parse(DATE), SLOT,
            "1-2", "AVAILABLE", null, "N1", "R1",
            OffsetDateTime.parse("2026-12-16T10:00:00+08:00"),
            OffsetDateTime.parse("2026-12-16T12:00:00+08:00"));
    private static final PublishedLayout V1 = new PublishedLayout(ROOM, 1, 3, 2, 2, NOW.minusSeconds(3600),
            List.of(new Position("internal-a", 1, 1, BigDecimal.ZERO, BigDecimal.ZERO),
                    new Position("internal-b", 1, 2, BigDecimal.ONE, BigDecimal.ZERO),
                    new Position("internal-c", 2, 1, BigDecimal.ZERO, BigDecimal.ONE)));
    private static final PublishedLayout V2 = new PublishedLayout(ROOM, 2, 3, 2, 2, NOW.minusSeconds(1800),
            List.of(new Position("internal-a", 2, 2, new BigDecimal("1.5"), new BigDecimal("1.5")),
                    new Position("internal-d", 1, 1, new BigDecimal("0.5"), new BigDecimal("0.5")),
                    new Position("internal-e", 2, 1, new BigDecimal("0.25"), BigDecimal.ONE)));

    private JdbcTemplate jdbc;
    private InMemoryPages pages;
    private ProjectionSyncService sync;
    private SeatMapQuery query;
    private PublishedLayout currentLayout = V1;

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:twin_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  capacity INT NOT NULL, published_at TIMESTAMP(3) NOT NULL,
                  projected_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY (room_id, layout_version))
                """);
        jdbc.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, row_no SMALLINT, col_no SMALLINT,
                  x DECIMAL(14,6) NOT NULL, y DECIMAL(14,6) NOT NULL,
                  PRIMARY KEY (room_id, layout_version, pos_id))
                """);
        jdbc.execute("""
                CREATE TABLE layout_head (room_id VARCHAR(64) NOT NULL PRIMARY KEY,
                  layout_version INT NOT NULL, switched_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3))
                """);
        jdbc.execute("""
                CREATE TABLE seat_display_state (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, display_state VARCHAR(24) NOT NULL DEFAULT 'UNCONFIRMED',
                  camera_id VARCHAR(64), session_id VARCHAR(64), source VARCHAR(16),
                  capture_time TIMESTAMP(3), publish_time TIMESTAMP(3),
                  last_valid_capture_time TIMESTAMP(3), valid BOOLEAN NOT NULL DEFAULT FALSE,
                  invalid_type VARCHAR(24), signal_at TIMESTAMP(3),
                  restricted BOOLEAN, restriction_at TIMESTAMP(3),
                  updated_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  PRIMARY KEY (room_id, layout_version, pos_id))
                """);
        jdbc.execute("""
                CREATE TABLE inbox_event (event_id CHAR(36) NOT NULL PRIMARY KEY,
                  event_type VARCHAR(32) NOT NULL, schema_version INT NOT NULL,
                  object_hash VARBINARY(32) NOT NULL, business_version VARCHAR(64) NOT NULL,
                  occurred_at TIMESTAMP(3) NOT NULL, payload_hash VARBINARY(32) NOT NULL,
                  trace_id CHAR(36) NOT NULL, processed_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3),
                  UNIQUE (event_type, object_hash, business_version, occurred_at))
                """);
        var tx = new TransactionTemplate(new DataSourceTransactionManager(db));
        var projection = new JdbcLayoutProjection(jdbc, tx);
        var store = new JdbcProjectionEventStore(jdbc, tx, projection);
        pages = new InMemoryPages();
        var reader = new DetailSnapshotReader((eligible, traceId) -> new DetailSnapshotReader.Resources(
                new DetailPage.Room("博学楼2号楼", 1, "A101"), false, Optional.of(currentLayout)),
                projection, pages, CLOCK);
        query = new SeatMapQuery((slot, traceId) -> Optional.of(ELIGIBLE), reader,
                (traceId, caller, roomId, denial, at) -> {}, CLOCK);
        sync = new ProjectionSyncService((roomId, version, traceId) -> {
            if (!ROOM.equals(roomId)) {
                return null;
            }
            return version == 1 ? V1 : version == 2 ? V2 : null;
        }, store, roomId -> {});
    }

    @Test
    void tcD008SimulatedRoundsHonorBBusinessStateAndSource() {
        assertThat(sync.handle(layoutChanged(1))).isEqualTo(Outcome.APPLIED);
        Instant t1 = Instant.parse("2026-12-16T02:29:10Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 2, 1, t1, Source.SIMULATED, List.of(
                new SeatUpdate("internal-a", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-b", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-c", SeatState.RESERVED_BY_ITEM, true))))).isEqualTo(Outcome.APPLIED);
        var first = detail();
        assertThat(first.detail().source()).isEqualTo(DetailPage.Source.SIMULATED);
        assertThat(first.detail().latestCaptureTime().toInstant()).isEqualTo(t1);
        var firstStates = statesByPosition(first);
        assertThat(firstStates.get("internal-a").displayState()).isEqualTo(DisplayState.OCCUPIED);
        assertThat(firstStates.get("internal-b").displayState()).isEqualTo(DisplayState.FREE);
        assertThat(firstStates.get("internal-c").displayState()).isEqualTo(DisplayState.RESERVED_BY_ITEM);

        Instant t2 = Instant.parse("2026-12-16T02:29:20Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 3, 1, t2, Source.SIMULATED, List.of(
                new SeatUpdate("internal-a", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-b", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-c", SeatState.RESERVED_BY_ITEM, true))))).isEqualTo(Outcome.APPLIED);
        var second = detail();
        assertThat(second.detail().source()).isEqualTo(DetailPage.Source.SIMULATED);
        assertThat(second.detail().latestCaptureTime().toInstant()).isEqualTo(t2);
        assertThat(statesByPosition(second).get("internal-a").displayState())
                .isEqualTo(DisplayState.OCCUPIED);
        assertThat(statesByPosition(second).get("internal-b").displayState())
                .isEqualTo(DisplayState.OCCUPIED);

        Instant t3 = Instant.parse("2026-12-16T02:29:30Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 4, 1, t3, Source.SIMULATED, List.of(
                new SeatUpdate("internal-a", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-b", SeatState.RESERVED_BY_ITEM, true),
                new SeatUpdate("internal-c", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);
        var third = detail();
        assertThat(third.detail().source()).isEqualTo(DetailPage.Source.SIMULATED);
        assertThat(third.detail().latestCaptureTime().toInstant()).isEqualTo(t3);
        var thirdStates = statesByPosition(third);
        assertThat(thirdStates.get("internal-a").displayState()).isEqualTo(DisplayState.FREE);
        assertThat(thirdStates.get("internal-b").displayState()).isEqualTo(DisplayState.RESERVED_BY_ITEM);
        assertThat(thirdStates.get("internal-c").displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inbox_event "
                + "WHERE event_type = 'seat.state.published'", Integer.class)).isEqualTo(3);
    }

    @Test
    void tcD012LayoutRemapDoesNotInheritOldStateAndRejectsOldFrames() {
        assertThat(sync.handle(layoutChanged(1))).isEqualTo(Outcome.APPLIED);
        Instant oldCapture = Instant.parse("2026-12-16T02:29:10Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 2, 1, oldCapture, Source.SIMULATED, List.of(
                new SeatUpdate("internal-a", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-b", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-c", SeatState.RESERVED_BY_ITEM, true))))).isEqualTo(Outcome.APPLIED);
        var oldPage = detail();
        Set<String> oldKeys = new HashSet<>();
        oldPage.detail().seats().forEach(seat -> oldKeys.add(seat.seatKey()));
        assertThat(statesByPosition(oldPage).get("internal-a").displayState())
                .isEqualTo(DisplayState.OCCUPIED);

        currentLayout = V2;
        assertThat(sync.handle(layoutChanged(2))).isEqualTo(Outcome.APPLIED);
        assertThat(jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id = ?",
                Integer.class, ROOM)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seat_display_state WHERE layout_version = 2 "
                + "AND display_state = 'UNCONFIRMED' AND valid = FALSE", Integer.class)).isEqualTo(3);

        var remapped = detail();
        assertThat(remapped.pageId()).isNotEqualTo(oldPage.pageId());
        assertThat(remapped.detail().layoutVersion()).isEqualTo(2);
        assertThat(remapped.detail().seats()).hasSize(3);
        Set<String> newKeys = new HashSet<>();
        remapped.detail().seats().forEach(seat -> newKeys.add(seat.seatKey()));
        assertThat(newKeys).doesNotContainAnyElementsOf(oldKeys);
        Map<String, String> mapping = pages.saved.get(remapped.pageId()).positions();
        assertThat(mapping.values()).containsExactlyInAnyOrder("internal-a", "internal-d", "internal-e");
        assertThat(mapping.values()).doesNotContain("internal-b");
        var remappedStates = statesByPosition(remapped);
        assertThat(remappedStates.get("internal-a").displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(remappedStates.get("internal-d").displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(remappedStates.get("internal-e").displayState()).isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(remappedStates.get("internal-a").x()).isEqualByComparingTo("1.5");
        assertThat(remappedStates.get("internal-a").y()).isEqualByComparingTo("1.5");

        Instant lateOldVersion = Instant.parse("2026-12-16T02:29:40Z");
        UUID oldEventId = UUID.randomUUID();
        SeatFrame oldVersionFrame = frame(oldEventId, 3, 1, lateOldVersion, Source.SIMULATED, List.of(
                new SeatUpdate("internal-a", SeatState.AVAILABLE, true)));
        int inboxBeforeOldFrame = inboxCount();
        assertThat(sync.handle(oldVersionFrame)).isEqualTo(Outcome.STALE);
        assertThat(inboxCount()).isEqualTo(inboxBeforeOldFrame);
        assertThat(sync.handle(oldVersionFrame)).isEqualTo(Outcome.STALE);
        assertThat(inboxCount()).isEqualTo(inboxBeforeOldFrame);
        assertThat(statesByPosition(detail()).get("internal-a").displayState())
                .isEqualTo(DisplayState.UNCONFIRMED);
        assertThat(jdbc.queryForObject("SELECT display_state FROM seat_display_state "
                + "WHERE layout_version = 1 AND pos_id = 'internal-a'", String.class)).isEqualTo("OCCUPIED");

        Instant newCapture = Instant.parse("2026-12-16T02:29:50Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 4, 2, newCapture, Source.SIMULATED, List.of(
                new SeatUpdate("internal-a", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-d", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-e", SeatState.UNKNOWN, false))))).isEqualTo(Outcome.APPLIED);
        var refreshed = detail();
        assertThat(refreshed.detail().latestCaptureTime().toInstant()).isEqualTo(newCapture);
        var refreshedStates = statesByPosition(refreshed);
        assertThat(refreshedStates.get("internal-a").displayState()).isEqualTo(DisplayState.OCCUPIED);
        assertThat(refreshedStates.get("internal-d").displayState()).isEqualTo(DisplayState.FREE);
        assertThat(refreshedStates.get("internal-e").displayState()).isEqualTo(DisplayState.UNCONFIRMED);

        Instant olderNewVersion = Instant.parse("2026-12-16T02:29:45Z");
        assertThat(sync.handle(frame(UUID.randomUUID(), 5, 2, olderNewVersion, Source.SIMULATED, List.of(
                new SeatUpdate("internal-a", SeatState.AVAILABLE, true),
                new SeatUpdate("internal-d", SeatState.OCCUPIED, true),
                new SeatUpdate("internal-e", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.LATE);
        assertThat(statesByPosition(detail()).get("internal-a").displayState())
                .isEqualTo(DisplayState.OCCUPIED);
    }

    private DetailPage detail() {
        Result result = query.query(STUDENT, new RoomSlot(ROOM, LocalDate.parse(DATE), SLOT),
                new Recommendation(null, null, null), TRACE);
        assertThat(result).isInstanceOf(DetailPage.class);
        return (DetailPage) result;
    }

    private int inboxCount() {
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM inbox_event", Integer.class);
        return count == null ? 0 : count;
    }

    private Map<String, DetailPage.Seat> statesByPosition(DetailPage page) {
        Map<String, String> mapping = pages.saved.get(page.pageId()).positions();
        var byPosition = new HashMap<String, DetailPage.Seat>();
        for (DetailPage.Seat seat : page.detail().seats()) {
            byPosition.put(mapping.get(seat.seatKey()), seat);
        }
        return byPosition;
    }

    private static SeatFrame frame(UUID eventId, long aggregateVersion, long layoutVersion, Instant capture,
                                   Source source, List<SeatUpdate> seats) {
        return new SeatFrame(eventId, "seat.state.published", 1, "B", ROOM + ":CAM1", aggregateVersion,
                capture.plusSeconds(2), TRACE, ROOM, layoutVersion, "CAM1", "S1", capture,
                capture.plusSeconds(1), source, "v1", seats);
    }

    private static LayoutChanged layoutChanged(long version) {
        return new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM, version,
                Instant.parse("2026-12-16T02:30:00Z"), TRACE, ROOM, version);
    }

    private static final class InMemoryPages implements DetailSnapshotReader.Pages {
        record Saved(Caller caller, RoomEligibility slot, long version, Map<String, String> positions, PageSnapshot snapshot,
                     Duration remaining) {
        }

        final Map<String, Saved> saved = new HashMap<>();

        @Override
        public boolean save(String pageId, Caller caller, RoomEligibility slot, long version,
                            Map<String, String> positions, PageSnapshot snapshot, Duration remaining) {
            saved.put(pageId, new Saved(caller, slot, version, Map.copyOf(positions), snapshot, remaining));
            return true;
        }
    }
}
