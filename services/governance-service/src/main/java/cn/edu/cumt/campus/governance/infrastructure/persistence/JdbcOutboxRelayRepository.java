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

/**
 * 基于 JdbcTemplate 的发件箱认领与状态更新实现。
 */
@Repository
public class JdbcOutboxRelayRepository implements OutboxRelayRepository {

    private static final Instant EPOCH = Instant.EPOCH;

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcOutboxRelayRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     */
    public JdbcOutboxRelayRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 查询到期待投递或租约已过期的 PENDING 发件箱事件。
     *
     * @param now 当前时刻（UTC）
     * @param limit 批量查询数量上限
     * @return 处理结果或查询结果
     */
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

    /**
     * 以租约令牌 CAS 认领待投递事件。
     *
     * @param eventId 健康事件标识
     * @param expectedStatus 期望的当前状态
     * @param expectedRetryCount 期望的当前重试次数
     * @param expectedLeaseUntil 期望的当前租约截止时间
     * @param leaseUntil 新租约截止时间
     * @param leaseToken 本次认领的租约令牌
     * @param now 当前时刻（UTC）
     * @return 处理结果或查询结果
     */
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

    /**
     * 在租约仍有效时标记事件已发布。
     *
     * @param eventId 健康事件标识
     * @param leaseToken 本次认领的租约令牌
     * @param publishedAt 发布时间
     * @return 处理结果或查询结果
     */
    @Override
    public boolean markPublished(String eventId, String leaseToken, Instant publishedAt) {
        int rows = jdbcTemplate.update("""
                        UPDATE outbox_event
                        SET status = 'PUBLISHED', published_at = ?,
                            lease_until = NULL, lease_token = NULL, last_error = NULL
                        WHERE event_id = ? AND status = 'SENDING' AND lease_token = ?
                        """,
                toUtcDateTime(publishedAt), eventId, leaseToken);
        return rows == 1;
    }

    /**
     * 在租约仍有效时记录投递失败、重试次数与下次重试时间。
     *
     * @param eventId 健康事件标识
     * @param leaseToken 本次认领的租约令牌
     * @param expectedRetryCount 期望的当前重试次数
     * @param newRetryCount 更新后的重试次数
     * @param newStatus 更新后的状态
     * @param nextRetryAt 下次重试时间
     * @param lastError 脱敏后的最近一次失败原因
     * @return 处理结果或查询结果
     */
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
