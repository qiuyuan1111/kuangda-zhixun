package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.OutboxEventRow;
import cn.edu.cumt.campus.governance.domain.port.OutboxRelayRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Repository
public class JdbcOutboxRelayRepository implements OutboxRelayRepository {

    private static final Instant EPOCH = Instant.EPOCH;

    private final JdbcTemplate jdbcTemplate;

    public JdbcOutboxRelayRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    @Override
    public List<OutboxEventRow> findDispatchable(Instant now, int limit) {
        return jdbcTemplate.query("""
                        SELECT event_id, topic, aggregate_key, payload, status, retry_count, next_retry_at, lease_until
                        FROM outbox_event
                        WHERE (status = 'PENDING' AND next_retry_at <= ?)
                           OR (status = 'SENDING' AND lease_until IS NOT NULL AND lease_until <= ?)
                        ORDER BY created_at ASC, event_id ASC
                        LIMIT ?
                        """,
                (rs, rowNum) -> mapRow(rs),
                toUtcDateTime(now), toUtcDateTime(now), limit);
    }

    @Override
    public boolean claim(
            String eventId,
            String expectedStatus,
            int expectedRetryCount,
            Instant expectedLeaseUntil,
            Instant leaseUntil,
            String leaseToken,
            Instant now
    ) {
        int rows = jdbcTemplate.update("""
                        UPDATE outbox_event
                        SET status = 'SENDING', lease_until = ?, lease_token = ?, next_retry_at = ?
                        WHERE event_id = ? AND status = ? AND retry_count = ?
                          AND COALESCE(lease_until, ?) = ?
                        """,
                toUtcDateTime(leaseUntil), leaseToken, toUtcDateTime(leaseUntil),
                eventId, expectedStatus, expectedRetryCount,
                toUtcDateTime(EPOCH), toUtcDateTime(expectedLeaseUntil == null ? EPOCH : expectedLeaseUntil));
        return rows == 1;
    }

    @Override
    public boolean markPublished(String eventId, String leaseToken, Instant publishedAt) {
        int rows = jdbcTemplate.update("""
                        UPDATE outbox_event
                        SET status = 'PUBLISHED', published_at = ?, lease_until = NULL, lease_token = NULL, last_error = NULL
                        WHERE event_id = ? AND status = 'SENDING' AND lease_token = ?
                        """,
                toUtcDateTime(publishedAt), eventId, leaseToken);
        return rows == 1;
    }

    @Override
    public boolean markFailed(
            String eventId,
            String leaseToken,
            int expectedRetryCount,
            int newRetryCount,
            String newStatus,
            Instant nextRetryAt,
            String lastError
    ) {
        int rows = jdbcTemplate.update("""
                        UPDATE outbox_event
                        SET status = ?, retry_count = ?, next_retry_at = ?, last_error = ?,
                            lease_until = NULL, lease_token = NULL
                        WHERE event_id = ? AND status = 'SENDING' AND lease_token = ? AND retry_count = ?
                        """,
                newStatus, newRetryCount, toUtcDateTime(nextRetryAt), lastError,
                eventId, leaseToken, expectedRetryCount);
        return rows == 1;
    }

    private static OutboxEventRow mapRow(ResultSet rs) throws SQLException {
        return new OutboxEventRow(
                rs.getString("event_id"),
                rs.getString("topic"),
                rs.getString("aggregate_key"),
                rs.getString("payload"),
                rs.getString("status"),
                rs.getInt("retry_count"),
                instant(rs, "next_retry_at"),
                instant(rs, "lease_until"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp value = rs.getTimestamp(column);
        return value == null ? null : value.toLocalDateTime().toInstant(ZoneOffset.UTC);
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
