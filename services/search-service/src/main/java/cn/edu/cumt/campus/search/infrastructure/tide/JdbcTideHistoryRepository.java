package cn.edu.cumt.campus.search.infrastructure.tide;

import cn.edu.cumt.campus.search.domain.model.RoomTideSample;
import cn.edu.cumt.campus.search.domain.model.TideFrameSample;
import cn.edu.cumt.campus.search.domain.port.TideHistoryRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/**
 * C 自有库 campus_search 的潮汐日聚合仓库：
 * consumed_event 去重 + room_tide_daily 累加，均在同一事务内完成。
 */
@Repository
public class JdbcTideHistoryRepository implements TideHistoryRepository {

    private static final String INSERT_CONSUMED = """
            INSERT IGNORE INTO consumed_event
            (event_id, event_type, source_service, schema_version, business_key,
             business_version, occurred_at, status, trace_id)
            VALUES (?, 'seat.state.published', 'B', 1, ?, ?, ?, 'APPLIED', ?)
            """;

    private static final String UPSERT_DAILY = """
            INSERT INTO room_tide_daily
            (room_id, slot, stat_date, room_available,
             decidable_seats_total, unknown_seats_total, recommendable_free_total,
             sample_count, source, first_capture_at, last_capture_at)
            VALUES (?, ?, ?, 1, ?, ?, ?, 1, 'KAFKA', ?, ?)
            ON DUPLICATE KEY UPDATE
              room_available = VALUES(room_available),
              decidable_seats_total = decidable_seats_total + VALUES(decidable_seats_total),
              unknown_seats_total = unknown_seats_total + VALUES(unknown_seats_total),
              recommendable_free_total = recommendable_free_total + VALUES(recommendable_free_total),
              sample_count = sample_count + 1,
              last_capture_at = GREATEST(last_capture_at, VALUES(last_capture_at)),
              updated_at = CURRENT_TIMESTAMP(3)
            """;

    private static final String SELECT_HISTORY = """
            SELECT stat_date, room_available,
                   ROUND(decidable_seats_total / sample_count) AS decidable_seats,
                   ROUND(unknown_seats_total / sample_count) AS unknown_seats,
                   ROUND(recommendable_free_total / sample_count) AS recommendable_free
            FROM room_tide_daily
            WHERE room_id = ? AND slot = ? AND stat_date < ? AND stat_date >= ?
              AND room_available = 1 AND sample_count > 0
            ORDER BY stat_date DESC
            """;

    private final JdbcTemplate jdbc;

    public JdbcTideHistoryRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public boolean record(TideFrameSample frame, LocalDate date, String slot) {
        String businessKey = frame.roomId() + ":" + frame.layoutVersion() + ":"
                + frame.cameraId() + ":" + frame.captureTime().toEpochMilli();
        int inserted = jdbc.update(INSERT_CONSUMED,
                frame.eventId(),
                businessKey,
                String.valueOf(frame.aggregateVersion()),
                LocalDateTime.ofInstant(frame.occurredAt(), ZoneOffset.UTC),
                frame.traceId());
        if (inserted == 0) {
            return false;
        }
        LocalDateTime captureAt = LocalDateTime.ofInstant(frame.captureTime(), ZoneOffset.UTC);
        jdbc.update(UPSERT_DAILY,
                frame.roomId(),
                slot,
                date,
                frame.decidableSeats(),
                frame.unknownSeats(),
                frame.recommendableFree(),
                captureAt,
                captureAt);
        return true;
    }

    @Override
    public List<RoomTideSample> listRoomHistory(String roomId, LocalDate arrivalDate, String slot, int lookbackDays) {
        int days = Math.max(1, lookbackDays);
        LocalDate from = arrivalDate.minusDays(days);
        return jdbc.query(SELECT_HISTORY, (rs, rowNum) -> new RoomTideSample(
                rs.getDate("stat_date").toLocalDate(),
                rs.getBoolean("room_available"),
                rs.getInt("decidable_seats"),
                rs.getInt("unknown_seats"),
                rs.getInt("recommendable_free")
        ), roomId, slot, arrivalDate, from);
    }
}