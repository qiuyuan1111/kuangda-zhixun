package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.port.InboxRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * 基于 JdbcTemplate 的 inbox 去重实现。
 */
@Repository
public class JdbcInboxRepository implements InboxRepository {

    private final JdbcTemplate jdbcTemplate;

    /**
     * 创建 {@link JdbcInboxRepository} 实例并注入所需依赖。
     *
     * @param jdbcTemplate 入参 {@code jdbcTemplate}
     */
    public JdbcInboxRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * 记录已处理事件幂等键，首次处理返回 true，重复返回 false。
     *
     * @param consumerGroup 入参 {@code consumerGroup}
     * @param sourceModule 来源模块编码（A/B/E）
     * @param eventId 健康事件标识
     * @param eventType 事件类型
     * @param aggregateKey 事件聚合键
     * @param aggregateVersion 事件聚合版本
     * @param occurredAt 事件发生时间（UTC）
     * @param processedAt 入参 {@code processedAt}
     * @return 处理结果或查询结果
     */
    @Override
    public boolean markProcessed(
            String consumerGroup,
            String sourceModule,
            String eventId,
            String eventType,
            String aggregateKey,
            long aggregateVersion,
            Instant occurredAt,
            Instant processedAt
    ) {
        int rows = jdbcTemplate.update("""
                        INSERT INTO inbox_event
                            (consumer_group, source_module, event_id, event_type, aggregate_key, aggregate_version,
                             occurred_at, processed_at)
                        SELECT ?, ?, ?, ?, ?, ?, ?, ?
                        WHERE NOT EXISTS (
                            SELECT 1 FROM inbox_event
                            WHERE consumer_group = ? AND source_module = ? AND event_id = ?
                        )
                        """,
                consumerGroup, sourceModule, eventId, eventType, aggregateKey, aggregateVersion,
                toUtcDateTime(occurredAt), toUtcDateTime(processedAt),
                consumerGroup, sourceModule, eventId);
        return rows == 1;
    }

    private static LocalDateTime toUtcDateTime(Instant instant) {
        return LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }
}
