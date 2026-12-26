package cn.edu.cumt.campus.governance.infrastructure.persistence;

import cn.edu.cumt.campus.governance.domain.port.InboxRepository;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

@Repository
public class JdbcInboxRepository implements InboxRepository {

    private final JdbcTemplate jdbcTemplate;

    public JdbcInboxRepository(JdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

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
