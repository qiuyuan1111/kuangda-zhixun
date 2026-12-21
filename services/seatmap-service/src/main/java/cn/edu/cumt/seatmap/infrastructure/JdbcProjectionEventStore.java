package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.ProjectionSyncService.Outcome;
import cn.edu.cumt.seatmap.application.ProjectionSyncService.Store;
import cn.edu.cumt.seatmap.domain.EventConflictException;
import cn.edu.cumt.seatmap.domain.InvalidProjectionEventException;
import cn.edu.cumt.seatmap.domain.ProjectionEvent;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.LayoutChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.MonitorInvalid;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.RestrictionChanged;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatFrame;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.SeatUpdate;
import cn.edu.cumt.seatmap.domain.ProjectionEvent.Source;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.RestrictionSnapshot;
import cn.edu.cumt.seatmap.domain.SeatSnapshot;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** 在同一本地事务中写入 inbox_event 与 D2 投影；同键异文或位置无效时整体回滚。 */
public final class JdbcProjectionEventStore implements Store {
    private static final String INSERT_INBOX = """
            INSERT INTO inbox_event
              (event_id, event_type, schema_version, object_hash, business_version, occurred_at, payload_hash, trace_id)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            """;
    private static final String SELECT_INBOX = """
            SELECT event_type, schema_version, object_hash, business_version, occurred_at, payload_hash, trace_id
              FROM inbox_event
            """;
    private static final String APPLY_FRAME = """
            UPDATE seat_display_state
               SET display_state = CASE WHEN ? = TRUE THEN
                       CASE ? WHEN 'AVAILABLE' THEN 'FREE' WHEN 'OCCUPIED' THEN 'OCCUPIED'
                              WHEN 'RESERVED_BY_ITEM' THEN 'RESERVED_BY_ITEM' ELSE 'UNCONFIRMED' END
                   ELSE 'UNCONFIRMED' END,
                   valid = ?, source = ?, camera_id = ?, session_id = ?,
                   capture_time = ?, publish_time = ?,
                   last_valid_capture_time = CASE WHEN ? = TRUE THEN ? ELSE last_valid_capture_time END
             WHERE room_id = ? AND layout_version = ? AND pos_id = ?
               AND (capture_time IS NULL OR capture_time < ?)
               AND (signal_at IS NULL OR signal_at < ?)
               AND invalid_type IS NULL
            """;
    private static final String APPLY_RESTRICTION = """
            UPDATE seat_display_state
               SET restricted = ?, restriction_at = ?
             WHERE room_id = ? AND layout_version = ? AND pos_id = ?
            """;

    private record InboxRow(String eventType, int schemaVersion, byte[] objectHash, String businessVersion,
                            LocalDateTime occurredAt, byte[] payloadHash, String traceId) {
    }

    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;
    private final JdbcLayoutProjection layouts;

    public JdbcProjectionEventStore(JdbcOperations jdbc, TransactionOperations transactions,
                                    JdbcLayoutProjection layouts) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.layouts = layouts;
    }

    @Override
    public Outcome applyFrame(SeatFrame frame) {
        return transactions.execute(status -> applyFrameInTransaction(frame));
    }

    @Override
    public Outcome applyInvalid(MonitorInvalid invalid) {
        return transactions.execute(status -> applyInvalidInTransaction(invalid));
    }

    @Override
    public Outcome applyLayoutChanged(LayoutChanged event, PublishedLayout layout) {
        return transactions.execute(status -> applyLayoutInTransaction(event, layout));
    }

    @Override
    public Outcome applyRestrictionChanged(RestrictionChanged event, RestrictionSnapshot snapshot) {
        if (snapshot == null || !event.roomId().equals(snapshot.roomId())
                || event.layoutVersion() != snapshot.layoutVersion()
                || snapshot.snapshotVersion() < event.snapshotVersion()) {
            throw new InvalidProjectionEventException("限制事件与快照范围不一致");
        }
        return transactions.execute(status -> applyRestrictionInTransaction(event, snapshot));
    }

    @Override
    public Outcome reconcileLatest(SeatSnapshot snapshot) {
        if (snapshot.source() == Source.REPLAY) {
            return Outcome.UNSUPPORTED_SOURCE;
        }
        return transactions.execute(status -> {
            Long head = head(snapshot.roomId());
            if (head == null) {
                return Outcome.LAYOUT_MISSING;
            }
            if (head != snapshot.layoutVersion()) {
                return Outcome.VERSION_MISMATCH;
            }
            int applied = applySeats(snapshot.roomId(), snapshot.layoutVersion(), snapshot.cameraId(),
                    snapshot.sessionId(), snapshot.source(), snapshot.captureTime(), snapshot.publishTime(),
                    snapshot.seats());
            return applied > 0 ? Outcome.APPLIED : Outcome.LATE;
        });
    }

    private Outcome applyFrameInTransaction(SeatFrame frame) {
        Long head = head(frame.roomId());
        if (head == null) {
            return Outcome.LAYOUT_MISSING;
        }
        if (head > frame.layoutVersion()) {
            return Outcome.STALE;
        }
        if (head < frame.layoutVersion()) {
            return Outcome.LAYOUT_NOT_READY;
        }
        if (!accept(frame)) {
            return Outcome.DUPLICATE;
        }
        int applied = applySeats(frame.roomId(), frame.layoutVersion(), frame.cameraId(), frame.sessionId(),
                frame.source(), frame.captureTime(), frame.publishTime(), frame.seats());
        return applied > 0 ? Outcome.APPLIED : Outcome.LATE;
    }

    private int applySeats(String roomId, long layoutVersion, String cameraId, String sessionId,
                           Source source, Instant captureInstant, Instant publishInstant,
                           List<SeatUpdate> updates) {
        Set<String> positions = new HashSet<>(jdbc.query(
                "SELECT pos_id FROM layout_position WHERE room_id = ? AND layout_version = ?",
                (rs, row) -> rs.getString(1), roomId, layoutVersion));
        var seats = updates.stream().sorted(Comparator.comparing(SeatUpdate::posId)).toList();
        for (SeatUpdate seat : seats) {
            if (!positions.contains(seat.posId())) {
                throw new InvalidProjectionEventException("帧位置不在当前布局");
            }
        }
        if (seats.size() != positions.size()) {
            throw new InvalidProjectionEventException("帧未包含当前布局全部位置");
        }
        LocalDateTime capture = utc(captureInstant);
        LocalDateTime publish = utc(publishInstant);
        int applied = 0;
        for (SeatUpdate seat : seats) {
            applied += jdbc.update(APPLY_FRAME, seat.valid(), seat.state().name(), seat.valid(),
                    source.name(), cameraId, sessionId, capture, publish,
                    seat.valid(), capture, roomId, layoutVersion, seat.posId(), capture, capture);
        }
        return applied;
    }

    private Outcome applyInvalidInTransaction(MonitorInvalid invalid) {
        Long head = head(invalid.roomId());
        if (head == null) {
            return Outcome.LAYOUT_MISSING;
        }
        if (!accept(invalid)) {
            return Outcome.DUPLICATE;
        }
        Integer mapped = jdbc.queryForObject(
                "SELECT COUNT(*) FROM seat_display_state WHERE room_id = ? AND layout_version = ? AND camera_id = ?",
                Integer.class, invalid.roomId(), head, invalid.cameraId());
        boolean fallback = mapped == null || mapped == 0;
        String cameraClause = fallback ? "" : " AND camera_id = ?";
        if (invalid.recoveredAt() != null) {
            LocalDateTime recovered = utc(invalid.recoveredAt());
            var args = new ArrayList<Object>();
            args.add(recovered);
            args.add(invalid.roomId());
            args.add(head);
            if (!fallback) {
                args.add(invalid.cameraId());
            }
            args.add(invalid.type().name());
            args.add(recovered);
            args.add(recovered);
            int cleared = jdbc.update("""
                    UPDATE seat_display_state
                       SET invalid_type = NULL, signal_at = ?
                     WHERE room_id = ? AND layout_version = ?
                    """ + cameraClause + """
                       AND invalid_type = ?
                       AND (signal_at IS NULL OR signal_at <= ?)
                       AND (capture_time IS NULL OR capture_time <= ?)
                    """, args.toArray());
            // 恢复先到时 invalid_type 仍为空：记录恢复水位，阻止同次旧失效随后覆盖并让旧状态经 signal_at 判定失效。
            var watermarkArgs = new ArrayList<Object>();
            watermarkArgs.add(recovered);
            watermarkArgs.add(invalid.roomId());
            watermarkArgs.add(head);
            if (!fallback) {
                watermarkArgs.add(invalid.cameraId());
            }
            watermarkArgs.add(recovered);
            int marked = jdbc.update("""
                    UPDATE seat_display_state
                       SET signal_at = ?
                     WHERE room_id = ? AND layout_version = ?
                    """ + cameraClause + """
                       AND invalid_type IS NULL
                       AND (signal_at IS NULL OR signal_at < ?)
                    """, watermarkArgs.toArray());
            return cleared + marked > 0 ? Outcome.APPLIED : Outcome.LATE;
        }
        LocalDateTime occurred = utc(invalid.signalOccurredAt());
        var args = new ArrayList<Object>();
        args.add(invalid.type().name());
        args.add(occurred);
        args.add(invalid.roomId());
        args.add(head);
        if (!fallback) {
            args.add(invalid.cameraId());
        }
        args.add(occurred);
        args.add(occurred);
        int updated = jdbc.update("""
                UPDATE seat_display_state
                   SET invalid_type = ?, signal_at = ?
                 WHERE room_id = ? AND layout_version = ?
                """ + cameraClause + """
                   AND (signal_at IS NULL OR signal_at < ?)
                   AND (capture_time IS NULL OR capture_time <= ?)
                """, args.toArray());
        if (updated == 0) {
            return Outcome.LATE;
        }
        return fallback ? Outcome.DEGRADED : Outcome.APPLIED;
    }

    private Outcome applyLayoutInTransaction(LayoutChanged event, PublishedLayout layout) {
        if (!event.roomId().equals(layout.roomId()) || event.layoutVersion() != layout.version()) {
            throw new InvalidProjectionEventException("布局事件与回查布局不一致");
        }
        Long head = head(event.roomId());
        if (head != null && head > event.layoutVersion()) {
            return Outcome.STALE;
        }
        if (head != null && head == event.layoutVersion()) {
            layouts.verify(layout);
            return accept(event) ? Outcome.APPLIED : Outcome.DUPLICATE;
        }
        if (!accept(event)) {
            return Outcome.DUPLICATE;
        }
        try {
            layouts.install(layout);
        } catch (DuplicateKeyException concurrent) {
            throw new EventConflictException("布局版本并发写入冲突");
        }
        return Outcome.APPLIED;
    }

    private Outcome applyRestrictionInTransaction(RestrictionChanged event, RestrictionSnapshot snapshot) {
        Long head = head(event.roomId());
        if (head == null) {
            return Outcome.LAYOUT_MISSING;
        }
        if (head > event.layoutVersion()) {
            return Outcome.STALE;
        }
        if (head != event.layoutVersion()) {
            return Outcome.VERSION_MISMATCH;
        }
        if (!accept(event)) {
            return Outcome.DUPLICATE;
        }
        Set<String> positions = new HashSet<>(jdbc.query(
                "SELECT pos_id FROM layout_position WHERE room_id = ? AND layout_version = ?",
                (rs, row) -> rs.getString(1), event.roomId(), event.layoutVersion()));
        if (!positions.contains(event.posId())) {
            throw new InvalidProjectionEventException("限制事件位置不在当前布局");
        }
        var items = new HashMap<String, RestrictionSnapshot.Item>();
        for (RestrictionSnapshot.Item item : snapshot.items()) {
            if (!positions.contains(item.posId())) {
                throw new InvalidProjectionEventException("限制快照位置不在当前布局");
            }
            items.put(item.posId(), item);
        }
        List<LocalDateTime> watermarks = jdbc.query("""
                SELECT restriction_at FROM seat_display_state
                 WHERE room_id = ? AND layout_version = ?
                 FOR UPDATE
                """, (rs, row) -> rs.getObject("restriction_at", LocalDateTime.class),
                event.roomId(), event.layoutVersion());
        long appliedVersion = 0;
        for (LocalDateTime stored : watermarks) {
            if (stored != null) {
                appliedVersion = Math.max(appliedVersion, stored.toInstant(ZoneOffset.UTC).toEpochMilli());
            }
        }
        if (appliedVersion >= snapshot.snapshotVersion()) {
            return Outcome.LATE;
        }
        LocalDateTime watermarkAt = watermark(snapshot.snapshotVersion());
        int updated = 0;
        for (String posId : positions.stream().sorted().toList()) {
            RestrictionSnapshot.Item item = items.get(posId);
            boolean restricted = item != null && item.restricted();
            updated += jdbc.update(APPLY_RESTRICTION, restricted, watermarkAt, event.roomId(),
                    event.layoutVersion(), posId);
        }
        return updated > 0 ? Outcome.APPLIED : Outcome.LATE;
    }

    private boolean accept(ProjectionEvent event) {
        byte[] objectHash = hash(event.aggregateKey());
        byte[] payloadHash = payloadHash(event);
        String businessVersion = Long.toString(event.aggregateVersion());
        LocalDateTime occurred = utc(event.occurredAt());
        var byId = jdbc.query(SELECT_INBOX + " WHERE event_id = ?", this::mapInbox,
                event.eventId().toString());
        if (!byId.isEmpty()) {
            InboxRow row = byId.getFirst();
            if (row.eventType().equals(event.eventType()) && row.schemaVersion() == event.schemaVersion()
                    && Arrays.equals(row.objectHash(), objectHash)
                    && row.businessVersion().equals(businessVersion)
                    && row.occurredAt().equals(occurred)
                    && Arrays.equals(row.payloadHash(), payloadHash)) {
                return false;
            }
            throw new EventConflictException("同 eventId 异文");
        }
        var byBusiness = jdbc.query(SELECT_INBOX + """
                 WHERE event_type = ? AND object_hash = ? AND business_version = ? AND occurred_at = ?
                """, this::mapInbox, event.eventType(), objectHash, businessVersion, occurred);
        if (!byBusiness.isEmpty()) {
            if (Arrays.equals(byBusiness.getFirst().payloadHash(), payloadHash)) {
                return false;
            }
            throw new EventConflictException("同业务键异文");
        }
        jdbc.update(INSERT_INBOX, event.eventId().toString(), event.eventType(), event.schemaVersion(),
                objectHash, businessVersion, occurred, payloadHash, event.traceId().toString());
        return true;
    }

    private InboxRow mapInbox(ResultSet rs, int row) throws SQLException {
        return new InboxRow(rs.getString("event_type"), rs.getInt("schema_version"),
                rs.getBytes("object_hash"), rs.getString("business_version"),
                rs.getObject("occurred_at", LocalDateTime.class), rs.getBytes("payload_hash"),
                rs.getString("trace_id"));
    }

    private Long head(String roomId) {
        return jdbc.query("SELECT layout_version FROM layout_head WHERE room_id = ? FOR UPDATE",
                rs -> rs.next() ? rs.getLong(1) : null, roomId);
    }

    @Override
    public boolean isLayoutStale(String roomId, long layoutVersion) {
        Long head = jdbc.query("SELECT layout_version FROM layout_head WHERE room_id = ?",
                rs -> rs.next() ? rs.getLong(1) : null, roomId);
        return head != null && head > layoutVersion;
    }

    private static byte[] payloadHash(ProjectionEvent event) {
        return switch (event) {
            case SeatFrame frame -> {
                var parts = new ArrayList<String>();
                parts.add(frame.eventType());
                parts.add(frame.roomId());
                parts.add(Long.toString(frame.layoutVersion()));
                parts.add(frame.cameraId());
                parts.add(frame.sessionId());
                parts.add(Long.toString(frame.captureTime().toEpochMilli()));
                parts.add(Long.toString(frame.publishTime().toEpochMilli()));
                parts.add(frame.source().name());
                parts.add(frame.modelVersion());
                for (SeatUpdate seat : frame.seats()) {
                    parts.add(seat.posId());
                    parts.add(seat.state().name());
                    parts.add(Boolean.toString(seat.valid()));
                }
                yield hash(parts.toArray(String[]::new));
            }
            case MonitorInvalid invalid -> hash(invalid.eventType(), invalid.roomId(), invalid.cameraId(),
                    invalid.type().name(),
                    invalid.lastValidCaptureTime() == null ? null
                            : Long.toString(invalid.lastValidCaptureTime().toEpochMilli()),
                    Long.toString(invalid.signalOccurredAt().toEpochMilli()),
                    invalid.recoveredAt() == null ? null : Long.toString(invalid.recoveredAt().toEpochMilli()));
            case LayoutChanged changed -> hash(changed.eventType(), changed.roomId(),
                    Long.toString(changed.layoutVersion()));
            case RestrictionChanged restriction -> hash(restriction.eventType(), restriction.roomId(),
                    restriction.posId(), Long.toString(restriction.layoutVersion()),
                    Boolean.toString(restriction.restricted()), restriction.reason(),
                    restriction.verifiedAt() == null ? null
                            : Long.toString(restriction.verifiedAt().toEpochMilli()),
                    restriction.repairedAt() == null ? null
                            : Long.toString(restriction.repairedAt().toEpochMilli()),
                    restriction.ticketNo(), Long.toString(restriction.snapshotVersion()));
        };
    }

    private static byte[] hash(String... parts) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            for (String part : parts) {
                byte[] bytes = part == null ? null : part.getBytes(StandardCharsets.UTF_8);
                int length = bytes == null ? -1 : bytes.length;
                digest.update((byte) (length >>> 24));
                digest.update((byte) (length >>> 16));
                digest.update((byte) (length >>> 8));
                digest.update((byte) length);
                if (bytes != null) {
                    digest.update(bytes);
                }
            }
            return digest.digest();
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("SHA-256 不可用", unavailable);
        }
    }

    private static LocalDateTime watermark(long snapshotVersion) {
        try {
            return LocalDateTime.ofInstant(Instant.ofEpochMilli(snapshotVersion), ZoneOffset.UTC);
        } catch (java.time.DateTimeException invalid) {
            throw new InvalidProjectionEventException("限制快照版本超出范围");
        }
    }

    private static LocalDateTime utc(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
