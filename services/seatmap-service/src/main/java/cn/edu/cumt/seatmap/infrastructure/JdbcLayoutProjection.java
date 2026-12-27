package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.DetailSnapshotReader.Projection;
import cn.edu.cumt.seatmap.domain.ProjectionNotReadyException;
import cn.edu.cumt.seatmap.domain.PublishedLayout;
import cn.edu.cumt.seatmap.domain.PublishedLayout.Position;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;

/** 同一条一致性读取得版本指针、几何位置与该版本状态。仅在首次见到新版时写库。 */
public final class JdbcLayoutProjection implements Projection {
    private static final String CURRENT = """
            SELECT h.layout_version, l.capacity, l.published_at, p.pos_id, p.row_no, p.col_no, p.x, p.y,
                   s.display_state, s.source, s.last_valid_capture_time, s.valid,
                   s.invalid_type, s.signal_at, s.restricted
              FROM layout_head h
              JOIN layout_projection l ON l.room_id = h.room_id AND l.layout_version = h.layout_version
              LEFT JOIN layout_position p ON p.room_id = l.room_id AND p.layout_version = l.layout_version
              LEFT JOIN seat_display_state s ON s.room_id = p.room_id
                   AND s.layout_version = p.layout_version AND s.pos_id = p.pos_id
             WHERE h.room_id = ?
            """;
    private static final String SWITCH = """
            INSERT INTO layout_head (room_id, layout_version) VALUES (?, ?)
            ON DUPLICATE KEY UPDATE
              switched_at = CASE WHEN layout_version < ? THEN CURRENT_TIMESTAMP(3) ELSE switched_at END,
              layout_version = GREATEST(layout_version, ?)
            """;
    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    public JdbcLayoutProjection(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public Map<String, SeatObservation> read(PublishedLayout layout) {
        var current = current(layout);
        if (current != null) {
            return current;
        }
        try {
            transactions.executeWithoutResult(status -> install(layout));
        } catch (DuplicateKeyException concurrent) {
            // 其他副本可能抢先提交同一版本。回滚本次事务后仍需逐点验证，不能只比较版本号。
        }
        var loaded = current(layout);
        if (loaded == null) {
            throw conflict();
        }
        return loaded;
    }

    /** 只读查询遇到投影缺失或版本落后时抛出 ProjectionNotReadyException；版本/几何不一致仍由 current 抛冲突。 */
    public Map<String, SeatObservation> readExisting(PublishedLayout layout) {
        var rows = current(layout);
        if (rows == null) {
            throw new ProjectionNotReadyException("布局投影尚未就绪");
        }
        return Map.copyOf(rows);
    }

    void verify(PublishedLayout layout) {
        if (current(layout) == null) {
            throw conflict();
        }
    }

    void install(PublishedLayout layout) {
        String room = layout.roomId();
        long version = layout.version();
        jdbc.update("""
                INSERT INTO layout_projection (room_id, layout_version, capacity, published_at)
                VALUES (?, ?, ?, ?)
                """, room, version, layout.capacity(), LocalDateTime.ofInstant(layout.publishedAt(), ZoneOffset.UTC));
        jdbc.batchUpdate("""
                INSERT INTO layout_position (room_id, layout_version, pos_id, row_no, col_no, x, y)
                VALUES (?, ?, ?, ?, ?, ?, ?)
                """, layout.positions(), 256, (ps, seat) -> {
            ps.setString(1, room);
            ps.setLong(2, version);
            ps.setString(3, seat.posId());
            ps.setInt(4, seat.row());
            ps.setInt(5, seat.col());
            ps.setBigDecimal(6, seat.x());
            ps.setBigDecimal(7, seat.y());
        });
        int inserted = jdbc.update("""
                INSERT INTO seat_display_state (room_id, layout_version, pos_id)
                SELECT room_id, layout_version, pos_id FROM layout_position WHERE room_id = ? AND layout_version = ?
                """, room, version);
        if (inserted != layout.capacity()) {
            throw conflict();
        }
        jdbc.update(SWITCH, room, version, version, version);
    }

    private Map<String, SeatObservation> current(PublishedLayout layout) {
        return jdbc.query(CURRENT, rs -> {
            if (!rs.next() || rs.getLong("layout_version") < layout.version()) {
                return null;
            }
            if (rs.getLong("layout_version") != layout.version() || rs.getInt("capacity") != layout.capacity()
                    || !layout.publishedAt().equals(instant(rs, "published_at"))) {
                throw conflict();
            }
            var expected = new HashMap<String, Position>();
            layout.positions().forEach(p -> expected.put(p.posId(), p));
            var rows = new HashMap<String, SeatObservation>();
            do {
                String id = rs.getString("pos_id");
                Position p = expected.remove(id);
                if (p == null || p.x().compareTo(rs.getBigDecimal("x")) != 0
                        || p.y().compareTo(rs.getBigDecimal("y")) != 0
                        || (rs.getObject("row_no") != null
                            && (p.row() != rs.getInt("row_no") || p.col() != rs.getInt("col_no")))) {
                    throw conflict();
                }
                String state = rs.getString("display_state");
                if (state != null) {
                    rows.put(id, new SeatObservation(SeatObservation.State.valueOf(state), rs.getString("source"),
                            instant(rs, "last_valid_capture_time"), rs.getBoolean("valid"),
                            rs.getString("invalid_type"), instant(rs, "signal_at"),
                            rs.getObject("restricted", Boolean.class)));
                }
            } while (rs.next());
            if (!expected.isEmpty()) {
                throw conflict();
            }
            return rows;
        }, layout.roomId());
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static DataIntegrityViolationException conflict() {
        return new DataIntegrityViolationException("布局版本或位置不一致");
    }
}
