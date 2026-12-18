package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.SeatStreamService;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.ResultSetExtractor;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.Objects;

/** IF-D-02 订阅期间只读现行布局版本与全部位置投影；不写库、不读缓存。 */
public final class JdbcStreamProjection implements SeatStreamService.Projection {
    private static final String CURRENT = """
            SELECT h.layout_version, p.pos_id, s.display_state, s.source, s.last_valid_capture_time,
                   s.valid, s.invalid_type, s.signal_at, s.restricted
              FROM layout_head h
              JOIN layout_position p ON p.room_id = h.room_id AND p.layout_version = h.layout_version
              LEFT JOIN seat_display_state s ON s.room_id = p.room_id
                   AND s.layout_version = p.layout_version AND s.pos_id = p.pos_id
             WHERE h.room_id = ?
             ORDER BY p.pos_id
            """;
    private static final SeatObservation UNKNOWN = new SeatObservation(SeatObservation.State.UNCONFIRMED,
            null, null, false, null, null, null);
    private final JdbcOperations jdbc;

    public JdbcStreamProjection(JdbcOperations jdbc) {
        this.jdbc = Objects.requireNonNull(jdbc);
    }

    @Override
    public SeatStreamService.Current read(String roomId, long pageVersion) {
        ResultSetExtractor<SeatStreamService.Current> extractor = rs -> {
            if (!rs.next()) {
                return new SeatStreamService.LayoutMissing();
            }
            long head = rs.getLong("layout_version");
            if (head != pageVersion) {
                return new SeatStreamService.LayoutChanged(head);
            }
            var rows = new LinkedHashMap<String, SeatObservation>();
            do {
                String posId = rs.getString("pos_id");
                if (posId == null) {
                    continue;
                }
                String state = rs.getString("display_state");
                if (state == null) {
                    rows.put(posId, UNKNOWN);
                    continue;
                }
                rows.put(posId, new SeatObservation(SeatObservation.State.valueOf(state),
                        rs.getString("source"), instant(rs, "last_valid_capture_time"),
                        rs.getBoolean("valid"), rs.getString("invalid_type"), instant(rs, "signal_at"),
                        rs.getObject("restricted", Boolean.class)));
            } while (rs.next());
            return new SeatStreamService.LayoutState(head, rows);
        };
        return jdbc.query(CURRENT, extractor, roomId);
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
