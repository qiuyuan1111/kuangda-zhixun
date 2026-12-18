package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.domain.EventConflictException;
import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.InvalidType;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.MonitorInvalid;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatState;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.SeatSnapshot;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceTransactionManager;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JdbcProjectionEventStoreTest {
    private static final Instant T0 = Instant.parse("2026-12-16T02:00:00Z");
    private static final UUID TRACE = UUID.fromString("a42f92b0-9d71-4bd4-82e4-8d3417340321");
    private static final String ROOM = "R001";

    private JdbcTemplate jdbc;
    private JdbcLayoutProjection projection;
    private JdbcProjectionEventStore store;

    @BeforeEach
    void setUp() {
        var db = new DriverManagerDataSource("jdbc:h2:mem:event_" + UUID.randomUUID().toString()
                .replace("-", "") + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1", "sa", "");
        jdbc = new JdbcTemplate(db);
        jdbc.execute("""
                CREATE TABLE layout_projection (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  capacity INT NOT NULL, published_at TIMESTAMP(3) NOT NULL,
                  projected_at TIMESTAMP(3) DEFAULT CURRENT_TIMESTAMP(3), PRIMARY KEY (room_id, layout_version),
                  CONSTRAINT ck_layout_room CHECK (CHAR_LENGTH(TRIM(room_id)) > 0))
                """);
        jdbc.execute("""
                CREATE TABLE layout_position (room_id VARCHAR(64) NOT NULL, layout_version INT NOT NULL,
                  pos_id VARCHAR(64) NOT NULL, row_no SMALLINT, col_no SMALLINT,
                  x DECIMAL(14,6) NOT NULL, y DECIMAL(14,6) NOT NULL,
                  PRIMARY KEY (room_id, layout_version, pos_id),
                  CONSTRAINT ck_position_id CHECK (CHAR_LENGTH(TRIM(pos_id)) > 0),
                  CONSTRAINT fk_position_layout FOREIGN KEY (room_id, layout_version)
                    REFERENCES layout_projection (room_id, layout_version))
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
                  PRIMARY KEY (room_id, layout_version, pos_id),
                  CONSTRAINT fk_display_position FOREIGN KEY (room_id, layout_version, pos_id)
                    REFERENCES layout_position (room_id, layout_version, pos_id),
                  CONSTRAINT ck_source CHECK (source IS NULL OR source IN ('SIMULATED','LIVE')),
                  CONSTRAINT ck_display_identifiers CHECK (
                    (camera_id IS NULL OR CHAR_LENGTH(TRIM(camera_id)) > 0)
                    AND (session_id IS NULL OR CHAR_LENGTH(TRIM(session_id)) > 0)))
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
        projection = new JdbcLayoutProjection(jdbc, tx);
        store = new JdbcProjectionEventStore(jdbc, tx, projection);
    }

    @Test
    void appliesFrameMapsStatesAndDeduplicatesSameEvent() {
        install(v1());
        var frame = frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.RESERVED_BY_ITEM, true)));
        assertThat(store.applyFrame(frame)).isEqualTo(Outcome.APPLIED);
        assertThat(text("P1", "display_state")).isEqualTo("FREE");
        assertThat(booleanValue("P1", "valid")).isTrue();
        assertThat(text("P1", "source")).isEqualTo("LIVE");
        assertThat(time("P1", "capture_time")).isEqualTo(utc(T0));
        assertThat(time("P1", "last_valid_capture_time")).isEqualTo(utc(T0));
        assertThat(text("P2", "display_state")).isEqualTo("RESERVED_BY_ITEM");
        assertThat(count("inbox_event")).isOne();

        assertThat(store.applyFrame(frame)).isEqualTo(Outcome.DUPLICATE);
        assertThat(count("inbox_event")).isOne();
    }

    @Test
    void eventIdAndBusinessKeyConflictsRollBackAndKeepOriginalState() {
        install(v1());
        var first = frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.applyFrame(first)).isEqualTo(Outcome.APPLIED);

        var sameIdDifferentPayload = frame(first.eventId(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.OCCUPIED, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThatThrownBy(() -> store.applyFrame(sameIdDifferentPayload))
                .isInstanceOf(EventConflictException.class);
        assertThat(text("P1", "display_state")).isEqualTo("FREE");

        var sameBusinessDifferentPayload = frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.OCCUPIED, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThatThrownBy(() -> store.applyFrame(sameBusinessDifferentPayload))
                .isInstanceOf(EventConflictException.class);
        assertThat(count("inbox_event")).isOne();

        var sameBusinessSamePayload = frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.applyFrame(sameBusinessSamePayload)).isEqualTo(Outcome.DUPLICATE);
        assertThat(count("inbox_event")).isOne();
    }

    @Test
    void olderOrEqualCaptureCannotOverrideNewerState() {
        install(v1());
        var newer = frame(UUID.randomUUID(), 4, T0.plusSeconds(30), Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.OCCUPIED, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.applyFrame(newer)).isEqualTo(Outcome.APPLIED);

        var older = frame(UUID.randomUUID(), 5, T0.plusSeconds(60), Source.SIMULATED, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        var tooEarly = new SeatFrame(older.eventId(), older.eventType(), 1, "B", older.aggregateKey(),
                older.aggregateVersion(), older.occurredAt(), TRACE, ROOM, 1, "CAM1", "S1",
                T0.plusSeconds(10), T0.plusSeconds(11), Source.SIMULATED, "v1", older.seats());
        assertThat(store.applyFrame(tooEarly)).isEqualTo(Outcome.LATE);
        assertThat(text("P1", "display_state")).isEqualTo("OCCUPIED");
        assertThat(time("P1", "capture_time")).isEqualTo(utc(T0.plusSeconds(30)));
    }

    @Test
    void invalidFrameMapsUnknownAndRetainsLastValidCapture() {
        install(v1());
        assertThat(store.applyFrame(frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        assertThat(store.applyFrame(frame(UUID.randomUUID(), 3, T0.plusSeconds(1), Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.UNKNOWN, false),
                new SeatUpdate("P2", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        assertThat(text("P1", "display_state")).isEqualTo("UNCONFIRMED");
        assertThat(booleanValue("P1", "valid")).isFalse();
        assertThat(time("P1", "last_valid_capture_time")).isEqualTo(utc(T0));
    }

    @Test
    void layoutChangedInstallsNewVersionAndOldFramesCannotUpdateIt() {
        install(v1());
        assertThat(store.isLayoutStale(ROOM, 1)).isFalse();
        assertThat(store.isLayoutStale("other", 1)).isFalse();
        assertThat(store.applyFrame(frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.OCCUPIED, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        var changed = new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM, 2,
                T0.plusSeconds(60), TRACE, ROOM, 2);
        assertThat(store.applyLayoutChanged(changed, v2())).isEqualTo(Outcome.APPLIED);
        assertThat(store.isLayoutStale(ROOM, 1)).isTrue();
        assertThat(store.isLayoutStale(ROOM, 2)).isFalse();
        assertThat(jdbc.queryForObject("SELECT layout_version FROM layout_head WHERE room_id=?", Integer.class, ROOM))
                .isEqualTo(2);
        assertThat(count("layout_position")).isEqualTo(5);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seat_display_state WHERE layout_version=2",
                Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM seat_display_state WHERE layout_version=2 "
                + "AND display_state='UNCONFIRMED' AND valid=FALSE", Integer.class)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT display_state FROM seat_display_state "
                + "WHERE layout_version=1 AND pos_id='P1'", String.class)).isEqualTo("OCCUPIED");

        var oldFrame = new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1", 5,
                T0.plusSeconds(70), TRACE, ROOM, 1, "CAM1", "S1", T0.plusSeconds(61),
                T0.plusSeconds(62), Source.LIVE, "v1", List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.applyFrame(oldFrame)).isEqualTo(Outcome.STALE);
        assertThat(jdbc.queryForObject("SELECT display_state FROM seat_display_state "
                + "WHERE layout_version=2 AND pos_id='P1'", String.class)).isEqualTo("UNCONFIRMED");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inbox_event WHERE event_id = ?",
                Integer.class, oldFrame.eventId().toString())).isZero();

        var staleLayout = new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM, 1,
                T0.plusSeconds(70), TRACE, ROOM, 1);
        assertThat(store.applyLayoutChanged(staleLayout, v1())).isEqualTo(Outcome.STALE);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inbox_event WHERE event_id = ?",
                Integer.class, staleLayout.eventId().toString())).isZero();
    }


    @Test
    void futureLayoutFrameIsRetriedAfterLayoutInstalled() {
        install(v1());
        var futureFrame = new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1", 2,
                T0.plusSeconds(10), TRACE, ROOM, 2, "CAM1", "S1", T0.plusSeconds(8),
                T0.plusSeconds(9), Source.LIVE, "v1", List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.OCCUPIED, true),
                new SeatUpdate("P3", SeatState.RESERVED_BY_ITEM, true)));
        assertThat(store.applyFrame(futureFrame)).isEqualTo(Outcome.LAYOUT_NOT_READY);
        assertThat(count("inbox_event")).isZero();
        var changed = new LayoutChanged(UUID.randomUUID(), "layout.changed", 1, "A", ROOM, 2,
                T0.plusSeconds(20), TRACE, ROOM, 2);
        assertThat(store.applyLayoutChanged(changed, v2())).isEqualTo(Outcome.APPLIED);
        assertThat(store.applyFrame(futureFrame)).isEqualTo(Outcome.APPLIED);
        assertThat(jdbc.queryForObject("SELECT display_state FROM seat_display_state WHERE layout_version=2 AND pos_id='P1'",
                String.class)).isEqualTo("FREE");
        assertThat(jdbc.queryForObject("SELECT display_state FROM seat_display_state WHERE layout_version=2 AND pos_id='P2'",
                String.class)).isEqualTo("OCCUPIED");
        assertThat(jdbc.queryForObject("SELECT display_state FROM seat_display_state WHERE layout_version=2 AND pos_id='P3'",
                String.class)).isEqualTo("RESERVED_BY_ITEM");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM inbox_event WHERE event_id = ?", Integer.class,
                futureFrame.eventId().toString())).isEqualTo(1);
    }

    @Test
    void invalidSignalAndRecoveryRequireANewValidFrame() {
        install(v1());
        assertThat(store.applyFrame(frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);

        var invalid = invalid(UUID.randomUUID(), 3, T0.plusSeconds(10), InvalidType.STREAM_LOST, null);
        assertThat(store.applyInvalid(invalid)).isEqualTo(Outcome.APPLIED);
        assertThat(text("P1", "invalid_type")).isEqualTo("STREAM_LOST");
        assertThat(time("P1", "signal_at")).isEqualTo(utc(T0.plusSeconds(10)));
        assertThat(store.applyInvalid(invalid)).isEqualTo(Outcome.DUPLICATE);

        var olderSignal = invalid(UUID.randomUUID(), 2, T0.plusSeconds(5), InvalidType.PAUSED, null);
        assertThat(store.applyInvalid(olderSignal)).isEqualTo(Outcome.LATE);
        assertThat(text("P1", "invalid_type")).isEqualTo("STREAM_LOST");

        assertThat(store.applyFrame(frame(UUID.randomUUID(), 4, T0.plusSeconds(20), Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.LATE);
        assertThat(time("P1", "capture_time")).isEqualTo(utc(T0));

        var recovered = invalid(UUID.randomUUID(), 5, T0.plusSeconds(30), InvalidType.STREAM_LOST,
                T0.plusSeconds(30));
        assertThat(store.applyInvalid(recovered)).isEqualTo(Outcome.APPLIED);
        assertThat(text("P1", "invalid_type")).isNull();
        assertThat(time("P1", "signal_at")).isEqualTo(utc(T0.plusSeconds(30)));

        var beforeRecovery = new SeatFrame(UUID.randomUUID(), "seat.state.published", 1, "B", ROOM + ":CAM1", 6,
                T0.plusSeconds(40), TRACE, ROOM, 1, "CAM1", "S1", T0.plusSeconds(25), T0.plusSeconds(26),
                Source.LIVE, "v1", List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.applyFrame(beforeRecovery)).isEqualTo(Outcome.LATE);
        assertThat(text("P1", "display_state")).isEqualTo("FREE");

        assertThat(store.applyFrame(frame(UUID.randomUUID(), 7, T0.plusSeconds(31), Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.OCCUPIED, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        assertThat(text("P1", "display_state")).isEqualTo("OCCUPIED");
        assertThat(time("P1", "signal_at")).isEqualTo(utc(T0.plusSeconds(30)));
    }

    @Test
    void missingCameraMappingDegradesAllCurrentSeats() {
        install(v1());
        assertThat(store.applyFrame(frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true))))).isEqualTo(Outcome.APPLIED);
        var unknownCamera = new MonitorInvalid(UUID.randomUUID(), "monitor.invalid", 1, "B", ROOM + ":CAM9", 3,
                T0.plusSeconds(10), TRACE, ROOM, "CAM9", InvalidType.PAUSED, null, T0.plusSeconds(10), null);
        assertThat(store.applyInvalid(unknownCamera)).isEqualTo(Outcome.DEGRADED);
        assertThat(text("P1", "invalid_type")).isEqualTo("PAUSED");
    }

    @Test
    void missingLayoutAndUnknownPositionRollBackInboxAtomically() {
        var missing = frame(UUID.randomUUID(), 2, T0, Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.applyFrame(missing)).isEqualTo(Outcome.LAYOUT_MISSING);
        assertThat(count("inbox_event")).isZero();

        install(v1());
        assertThat(store.applyFrame(missing)).isEqualTo(Outcome.APPLIED);
        assertThat(text("P1", "display_state")).isEqualTo("FREE");
        assertThat(count("inbox_event")).isOne();

        var unknown = frame(UUID.randomUUID(), 3, T0.plusSeconds(5), Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.OCCUPIED, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true),
                new SeatUpdate("P-missing", SeatState.AVAILABLE, true)));
        assertThatThrownBy(() -> store.applyFrame(unknown))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThat(text("P1", "display_state")).isEqualTo("FREE");
        assertThat(count("inbox_event")).isOne();

        var partial = frame(UUID.randomUUID(), 4, T0.plusSeconds(10), Source.LIVE, List.of(
                new SeatUpdate("P1", SeatState.OCCUPIED, true)));
        assertThatThrownBy(() -> store.applyFrame(partial))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThat(text("P1", "display_state")).isEqualTo("FREE");
        assertThat(count("inbox_event")).isOne();
    }

    @Test
    void missingLayoutMonitorInvalidDoesNotPersistInboxBeforeRedelivery() {
        var invalid = invalid(UUID.randomUUID(), 3, T0.plusSeconds(10), InvalidType.STREAM_LOST, null);
        assertThat(store.applyInvalid(invalid)).isEqualTo(Outcome.LAYOUT_MISSING);
        assertThat(count("inbox_event")).isZero();

        install(v1());
        assertThat(store.applyInvalid(invalid)).isEqualTo(Outcome.DEGRADED);
        assertThat(text("P1", "invalid_type")).isEqualTo("STREAM_LOST");
        assertThat(count("inbox_event")).isOne();
        assertThat(store.applyInvalid(invalid)).isEqualTo(Outcome.DUPLICATE);
    }

    @Test
    void databaseFailureAfterInboxInsertRollsBackBothWrites() {
        install(v1());
        var replay = frame(UUID.randomUUID(), 2, T0, Source.REPLAY, List.of(
                new SeatUpdate("P1", SeatState.AVAILABLE, true),
                new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThatThrownBy(() -> store.applyFrame(replay)).isInstanceOf(DataAccessException.class);
        assertThat(count("inbox_event")).isZero();
        assertThat(text("P1", "display_state")).isEqualTo("UNCONFIRMED");
    }

    @Test
    void ifB02SnapshotReconcilesWithoutInboxAndKeepsOrderingRules() {
        install(v1());
        var snapshot = new SeatSnapshot(ROOM, 1, "CAM1", "S1", T0, T0.plusSeconds(1), Source.LIVE, "v1",
                List.of(new SeatUpdate("P1", SeatState.OCCUPIED, true),
                        new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.reconcileLatest(snapshot)).isEqualTo(Outcome.APPLIED);
        assertThat(text("P1", "display_state")).isEqualTo("OCCUPIED");
        assertThat(count("inbox_event")).isZero();

        var older = new SeatSnapshot(ROOM, 1, "CAM1", "S1", T0.minusSeconds(5), T0.minusSeconds(4),
                Source.SIMULATED, "v1", List.of(new SeatUpdate("P1", SeatState.AVAILABLE, true),
                        new SeatUpdate("P2", SeatState.AVAILABLE, true)));
        assertThat(store.reconcileLatest(older)).isEqualTo(Outcome.LATE);
        assertThat(text("P1", "display_state")).isEqualTo("OCCUPIED");

        var partial = new SeatSnapshot(ROOM, 1, "CAM1", "S1", T0.plusSeconds(10), T0.plusSeconds(11),
                Source.LIVE, "v1", List.of(new SeatUpdate("P1", SeatState.AVAILABLE, true)));
        assertThatThrownBy(() -> store.reconcileLatest(partial))
                .isInstanceOf(InvalidProjectionEventException.class);
        assertThat(text("P1", "display_state")).isEqualTo("OCCUPIED");

        var replay = new SeatSnapshot(ROOM, 1, "CAM1", "S1", T0.plusSeconds(10), T0.plusSeconds(11),
                Source.REPLAY, "v1", List.of(new SeatUpdate("P1", SeatState.AVAILABLE, true)));
        assertThat(store.reconcileLatest(replay)).isEqualTo(Outcome.UNSUPPORTED_SOURCE);
        var wrongVersion = new SeatSnapshot(ROOM, 2, "CAM1", "S1", T0.plusSeconds(10), T0.plusSeconds(11),
                Source.LIVE, "v1", List.of(new SeatUpdate("P1", SeatState.AVAILABLE, true)));
        assertThat(store.reconcileLatest(wrongVersion)).isEqualTo(Outcome.VERSION_MISMATCH);
        assertThat(count("inbox_event")).isZero();
    }

    private void install(PublishedLayout layout) {
        projection.install(layout);
    }

    private static PublishedLayout v1() {
        return new PublishedLayout(ROOM, 1, 2, 1, 2, T0.minusSeconds(3600), List.of(
                new Position("P1", 1, 1, BigDecimal.ONE, BigDecimal.ONE),
                new Position("P2", 1, 2, BigDecimal.TWO, BigDecimal.ONE)));
    }

    private static PublishedLayout v2() {
        return new PublishedLayout(ROOM, 2, 3, 2, 2, T0.plusSeconds(30), List.of(
                new Position("P1", 1, 1, BigDecimal.ONE, BigDecimal.ONE),
                new Position("P2", 1, 2, BigDecimal.TWO, BigDecimal.ONE),
                new Position("P3", 2, 2, BigDecimal.valueOf(2.5), BigDecimal.TWO)));
    }

    private static SeatFrame frame(UUID eventId, long aggregateVersion, Instant captureTime, Source source,
                                   List<SeatUpdate> seats) {
        return new SeatFrame(eventId, "seat.state.published", 1, "B", ROOM + ":CAM1", aggregateVersion,
                captureTime.plusSeconds(2), TRACE, ROOM, 1, "CAM1", "S1", captureTime,
                captureTime.plusSeconds(1), source, "v1", seats);
    }

    private static MonitorInvalid invalid(UUID eventId, long aggregateVersion, Instant occurredAt,
                                          InvalidType type, Instant recoveredAt) {
        return new MonitorInvalid(eventId, "monitor.invalid", 1, "B", ROOM + ":CAM1", aggregateVersion,
                occurredAt.plusSeconds(1), TRACE, ROOM, "CAM1", type, null, occurredAt, recoveredAt);
    }

    private String text(String posId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM seat_display_state WHERE layout_version=1 "
                + "AND pos_id=?", String.class, posId);
    }

    private Boolean booleanValue(String posId, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM seat_display_state WHERE layout_version=1 "
                + "AND pos_id=?", Boolean.class, posId);
    }

    private LocalDateTime time(String posId, String column) {
        Timestamp value = jdbc.queryForObject("SELECT " + column + " FROM seat_display_state WHERE layout_version=1 "
                + "AND pos_id=?", Timestamp.class, posId);
        return value == null ? null : value.toLocalDateTime();
    }

    private int count(String table) {
        Integer value = jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return value == null ? 0 : value;
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
