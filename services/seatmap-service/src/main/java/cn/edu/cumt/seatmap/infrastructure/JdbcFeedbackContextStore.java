package cn.edu.cumt.seatmap.infrastructure;

import cn.edu.cumt.seatmap.application.FeedbackContextService.IssueRecord;
import cn.edu.cumt.seatmap.application.FeedbackContextService.IssueWriteResult;
import cn.edu.cumt.seatmap.application.FeedbackContextService.LayoutLookup;
import cn.edu.cumt.seatmap.application.FeedbackContextService.LayoutMissing;
import cn.edu.cumt.seatmap.application.FeedbackContextService.PositionMissing;
import cn.edu.cumt.seatmap.application.FeedbackContextService.SeatFound;
import cn.edu.cumt.seatmap.application.FeedbackContextService.Store;
import cn.edu.cumt.seatmap.application.FeedbackContextService.VersionConflict;
import cn.edu.cumt.seatmap.domain.SeatObservation;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DataRetrievalFailureException;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.transaction.support.TransactionOperations;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

/** 复核现行布局版本、位置与 D2 观测，并追加 feedback_context_issue 最小审计。 */
public final class JdbcFeedbackContextStore implements Store {
    private static final String HEAD = """
            SELECT h.layout_version
              FROM layout_head h
              JOIN layout_projection l ON l.room_id = h.room_id AND l.layout_version = h.layout_version
             WHERE h.room_id = ?
            """;
    private static final String SEAT = """
            SELECT s.display_state, s.source, s.last_valid_capture_time, s.valid,
                   s.invalid_type, s.signal_at, s.restricted
              FROM layout_position p
              LEFT JOIN seat_display_state s ON s.room_id = p.room_id
                   AND s.layout_version = p.layout_version AND s.pos_id = p.pos_id
             WHERE p.room_id = ? AND p.layout_version = ? AND p.pos_id = ?
            """;
    private static final String INSERT = """
            INSERT INTO feedback_context_issue
              (jti, user_id, room_id, layout_version, pos_id, page_id, observed_at, source, issued_at, expires_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """;

    private record Row(SeatObservation observation) {}

    private static final String LOCK_HEAD = HEAD + " FOR UPDATE";
    private static final String POSITION_EXISTS = """
            SELECT COUNT(*) FROM layout_position
             WHERE room_id = ? AND layout_version = ? AND pos_id = ?
            """;

    private final JdbcOperations jdbc;
    private final TransactionOperations transactions;

    public JdbcFeedbackContextStore(JdbcOperations jdbc, TransactionOperations transactions) {
        this.jdbc = jdbc;
        this.transactions = transactions;
    }

    @Override
    public LayoutLookup readSeat(String roomId, long layoutVersion, String posId) {
        List<Long> heads = jdbc.query(HEAD, (rs, row) -> rs.getLong(1), roomId);
        if (heads.isEmpty()) {
            return new LayoutMissing();
        }
        long head = heads.getFirst();
        if (head != layoutVersion) {
            return new VersionConflict(head);
        }
        List<Row> rows = jdbc.query(SEAT, (rs, row) -> {
            String state = rs.getString("display_state");
            if (state == null) {
                return new Row(null);
            }
            try {
                return new Row(new SeatObservation(SeatObservation.State.valueOf(state), rs.getString("source"),
                        instant(rs, "last_valid_capture_time"), rs.getBoolean("valid"),
                        rs.getString("invalid_type"), instant(rs, "signal_at"),
                        rs.getObject("restricted", Boolean.class)));
            } catch (IllegalArgumentException invalid) {
                throw new DataRetrievalFailureException("座位状态投影无效");
            }
        }, roomId, layoutVersion, posId);
        if (rows.isEmpty()) {
            return new PositionMissing();
        }
        return new SeatFound(rows.getFirst().observation());
    }

    @Override
    public IssueWriteResult recordIssue(IssueRecord issue) {
        return transactions.execute(status -> {
            List<Long> heads = jdbc.query(LOCK_HEAD, (rs, row) -> rs.getLong(1), issue.roomId());
            if (heads.isEmpty()) {
                return IssueWriteResult.LAYOUT_MISSING;
            }
            if (heads.getFirst() != issue.layoutVersion()) {
                return IssueWriteResult.LAYOUT_CONFLICT;
            }
            Integer positions = jdbc.queryForObject(POSITION_EXISTS, Integer.class,
                    issue.roomId(), issue.layoutVersion(), issue.posId());
            if (positions == null || positions == 0) {
                return IssueWriteResult.LAYOUT_CONFLICT;
            }
            int rows = jdbc.update(INSERT, issue.jti(), issue.userId(), issue.roomId(), issue.layoutVersion(),
                    issue.posId(), issue.pageId(), utc(issue.observedAt()), issue.source(),
                    utc(issue.issuedAt()), utc(issue.expiresAt()));
            if (rows != 1) {
                throw new DataIntegrityViolationException("反馈签发记录写入行数异常");
            }
            return IssueWriteResult.STORED;
        });
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        LocalDateTime value = rs.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime utc(Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
