package cn.edu.cumt.campus.governance.infrastructure.outbox;

import cn.edu.cumt.campus.governance.domain.port.OutboxRelayRepository;
import cn.edu.cumt.campus.governance.support.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * OutboxKafkaRelayTest 自动化测试类。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("E 模块 Outbox Kafka 中继（restriction.changed 投递）测试")
class OutboxKafkaRelayTest {

    private static final Instant T0 = Instant.parse("2026-12-16T10:00:00Z");

    private final JdbcTemplate jdbcTemplate;

    private final OutboxRelayRepository repository;

    private MutableClock clock;

    @Autowired
    OutboxKafkaRelayTest(
            JdbcTemplate jdbcTemplate,
            OutboxRelayRepository repository
    ) {
        this.jdbcTemplate = jdbcTemplate;
        this.repository = repository;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM outbox_event");
        clock = new MutableClock(T0);
    }

    private void insertOutbox(
            String eventId, String aggregateKey, long version, String status, int retryCount,
            Instant nextRetryAt, Instant leaseUntil, String topic, String payload
    ) {
        LocalDateTime now = LocalDateTime.ofInstant(T0, ZoneOffset.UTC);
        jdbcTemplate.update("""
                        INSERT INTO outbox_event
                            (event_id, event_type, aggregate_key, aggregate_version, topic, payload, status,
                             retry_count, next_retry_at, lease_until, lease_token, last_error, created_at,
                             published_at, trace_id)
                        VALUES (?, 'restriction.changed', ?, ?, ?, ?, ?, ?, ?, ?, NULL, NULL, ?, NULL, ?)
                        """,
                eventId, aggregateKey, version, topic, payload, status, retryCount,
                LocalDateTime.ofInstant(nextRetryAt, ZoneOffset.UTC),
                leaseUntil == null ? null : LocalDateTime.ofInstant(leaseUntil, ZoneOffset.UTC),
                now, UUID.randomUUID().toString());
    }

    @Test
    @DisplayName("PENDING 事件投递成功标记 PUBLISHED 并记录 broker 确认时间")
    void publishedEventIsMarkedPublished() {
        String eventId = UUID.randomUUID().toString();
        insertOutbox(eventId, "B2-A302:1:P-71", 1, "PENDING", 0, T0.minusSeconds(1), null,
                "campus.restriction.changed.v1", "{\"eventId\":\"x\"}");
        List<String[]> sent = new ArrayList<>();
        OutboxEventSender sender = (topic, key, payload) -> sent.add(new String[]{topic, key, payload});
        OutboxKafkaRelay relay = new OutboxKafkaRelay(repository, sender, clock, 20, 30, 3);

        int dispatched = relay.pollAndDispatch();
        assertEquals(1, dispatched);
        assertEquals(1, sent.size());
        assertEquals("campus.restriction.changed.v1", sent.get(0)[0]);
        assertEquals("B2-A302:1:P-71", sent.get(0)[1]);
        assertEquals("{\"eventId\":\"x\"}", sent.get(0)[2]);
        MapRow row = row(eventId);
        assertEquals("PUBLISHED", row.status);
        assertNotNull(row.publishedAt);
        assertNull(row.leaseUntil);
        assertNull(row.leaseToken);
        assertEquals(0, relay.pollAndDispatch());
    }

    @Test
    @DisplayName("投递失败记录重试次数与退避时间，达到上限转 FAILED，过期 SENDING 可重新认领")
    void failedEventRetriesAndStaleLeaseIsReclaimed() {
        String failingId = UUID.randomUUID().toString();
        insertOutbox(failingId, "B2-A302:1:P-71", 1, "PENDING", 0, T0.minusSeconds(1), null,
                "campus.restriction.changed.v1", "{}");
        OutboxEventSender failing = (topic, key, payload) -> {
            throw new IllegalStateException("broker down");
        };
        OutboxKafkaRelay relay = new OutboxKafkaRelay(repository, failing, clock, 20, 30, 2);
        assertEquals(0, relay.pollAndDispatch());
        MapRow failed = row(failingId);
        assertEquals("PENDING", failed.status);
        assertEquals(1, failed.retryCount);
        assertTrue(failed.lastError.contains("broker down"));
        assertTrue(failed.nextRetryAt.isAfter(T0));
        assertNull(failed.leaseUntil);
        assertEquals(0, relay.pollAndDispatch());

        clock.advance(Duration.ofSeconds(11));
        assertEquals(0, relay.pollAndDispatch());
        MapRow exhausted = row(failingId);
        assertEquals("FAILED", exhausted.status);
        assertEquals(2, exhausted.retryCount);
        assertNull(exhausted.leaseUntil);

        String staleId = UUID.randomUUID().toString();
        insertOutbox(staleId, "B2-A302:1:P-72", 1, "SENDING", 0, T0.minusSeconds(5), T0.minusSeconds(1),
                "campus.restriction.changed.v1", "{}");
        List<String> sent = new ArrayList<>();
        OutboxKafkaRelay okRelay = new OutboxKafkaRelay(
                repository, (topic, key, payload) -> sent.add(topic), clock, 20, 30, 2);
        assertEquals(1, okRelay.pollAndDispatch());
        assertEquals(1, sent.size());
        assertEquals("PUBLISHED", row(staleId).status);
        assertFalse(row(staleId).status.equals("PENDING"));
    }

    private MapRow row(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT status, retry_count, next_retry_at, lease_until, lease_token, last_error, published_at FROM " +
                        "outbox_event WHERE event_id = ?",
                (rs, rowNum) -> new MapRow(
                        rs.getString("status"),
                        rs.getInt("retry_count"),
                        rs.getObject("next_retry_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        rs.getObject("lease_until", LocalDateTime.class) == null ? null
                                : rs.getObject("lease_until", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        rs.getString("lease_token"),
                        rs.getString("last_error") == null ? "" : rs.getString("last_error"),
                        rs.getObject("published_at", LocalDateTime.class) == null ? null
                                : rs.getObject("published_at", LocalDateTime.class).toInstant(ZoneOffset.UTC)),
                eventId);
    }

    private record MapRow(
            String status, int retryCount, Instant nextRetryAt, Instant leaseUntil,
            String leaseToken, String lastError, Instant publishedAt
    ) {
    }
}
