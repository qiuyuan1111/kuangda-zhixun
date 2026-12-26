package cn.edu.cumt.campus.governance.infrastructure.kafka;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.port.InboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HealthEventMessageListenerTest 自动化测试类。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("E 模块健康事件 Kafka 消费（A health.notice / B monitor.invalid）测试")
class HealthEventMessageListenerTest {

    private final HealthDiagnosisService healthDiagnosisService;

    private final JdbcTemplate jdbcTemplate;

    private final ObjectMapper objectMapper;

    private final InboxRepository inboxRepository;

    private final Clock clock;

    private final TransactionTemplate transactionTemplate;

    private HealthEventMessageListener listener;

    @Autowired
    HealthEventMessageListenerTest(
            HealthDiagnosisService healthDiagnosisService,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            InboxRepository inboxRepository,
            Clock clock,
            TransactionTemplate transactionTemplate
    ) {
        this.healthDiagnosisService = healthDiagnosisService;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.inboxRepository = inboxRepository;
        this.clock = clock;
        this.transactionTemplate = transactionTemplate;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM inbox_event");
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
        listener = new HealthEventMessageListener(objectMapper, healthDiagnosisService, inboxRepository,
                transactionTemplate, clock, "test-group");
    }

    private String healthNotice(String eventId, String healthType, String occurredAt, String recoveredAt) {
        return "{"
                + "\"eventId\":\"" + eventId + "\","
                + "\"eventType\":\"health.notice\","
                + "\"schemaVersion\":1,"
                + "\"sourceModule\":\"A\","
                + "\"aggregateKey\":\"scope:南湖校区:B2:公用多媒体:2026-12-16:3-4\","
                + "\"aggregateVersion\":1,"
                + "\"occurredAt\":\"" + occurredAt + "\","
                + "\"traceId\":\"550e8400-e29b-41d4-a716-446655440006\","
                + "\"payload\":{"
                + "\"healthType\":\"" + healthType + "\","
                + "\"scopeKey\":\"scope:南湖校区:B2:公用多媒体:2026-12-16:3-4\","
                + "\"scope\":{\"campus\":\"南湖校区\",\"buildingId\":\"B2\",\"venueCategory\":\"公用多媒体\","
                + "\"date\":\"2026-12-16\",\"periodPair\":\"3-4\",\"reason\":\"SOURCE_UNAVAILABLE\"},"
                + "\"taskId\":\"demo-task\","
                + "\"noticeId\":null,"
                + "\"occurredAt\":\"" + occurredAt + "\","
                + "\"recoveredAt\":" + (recoveredAt == null ? "null" : "\"" + recoveredAt + "\"")
                + "}}";
    }

    private String monitorInvalid(
            String eventId, String type, String occurredAt, String lastValid, String recoveredAt) {
        return "{"
                + "\"eventId\":\"" + eventId + "\","
                + "\"eventType\":\"monitor.invalid\","
                + "\"schemaVersion\":1,"
                + "\"sourceModule\":\"B\","
                + "\"aggregateKey\":\"R001:CAM1\","
                + "\"aggregateVersion\":2,"
                + "\"occurredAt\":\"" + occurredAt + "\","
                + "\"traceId\":\"a42f92b0-9d71-4bd4-82e4-8d3417340321\","
                + "\"payload\":{"
                + "\"roomId\":\"R001\","
                + "\"cameraId\":\"CAM1\","
                + "\"type\":\"" + type + "\","
                + "\"lastValidCaptureTime\":" + (lastValid == null ? "null" : "\"" + lastValid + "\"") + ","
                + "\"occurredAt\":\"" + occurredAt + "\""
                + (recoveredAt == null ? "" : ",\"recoveredAt\":\"" + recoveredAt + "\"")
                + "}}";
    }

    @Test
    @DisplayName("A health.notice 故障与恢复事件写入健康事件并按 eventId 去重")
    void consumesHealthNoticeAndRecovery() {
        String fault = healthNotice("evt-a-1", "FETCH_FAILED", "2026-12-16T02:00:00Z", null);
        Optional<HealthEvent> first = listener.process(fault, "health.notice", "A");
        assertTrue(first.isPresent());
        HealthEvent event = first.get();
        assertEquals("A", event.sourceModule());
        assertEquals("FETCH_FAILED", event.healthType());
        assertEquals("scope:南湖校区:B2:公用多媒体:2026-12-16:3-4", event.scopeKey());
        assertEquals("OPEN", event.status());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event", Integer.class));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event_log", Integer.class));
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_event", Integer.class));

        // 同一 eventId 重复投递由 inbox 去重直接跳过
        assertTrue(listener.process(fault, "health.notice", "A").isEmpty());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event_log", Integer.class));

        String recovery = healthNotice("evt-a-2", "RECOVERED", "2026-12-16T02:10:00Z", null);
        Optional<HealthEvent> recovered = listener.process(recovery, "health.notice", "A");
        assertTrue(recovered.isPresent());
        assertEquals(event.eventId(), recovered.get().eventId());
        assertEquals("RECOVERED", recovered.get().status());
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event_log", Integer.class));
        assertEquals(2, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_event", Integer.class));
    }

    @Test
    @DisplayName("B monitor.invalid 断流与恢复事件映射到健康事件，非法消息被忽略")
    void consumesMonitorInvalidAndRecovery() {
        String streamLost = monitorInvalid("evt-b-1", "STREAM_LOST", "2026-12-16T10:00:00+08:00", null, null);
        Optional<HealthEvent> first = listener.process(streamLost, "monitor.invalid", "B");
        assertTrue(first.isPresent());
        HealthEvent event = first.get();
        assertEquals("B", event.sourceModule());
        assertEquals("STREAM_LOST", event.healthType());
        assertEquals("R001", event.roomId());
        assertEquals("R001:CAM1", event.scopeKey());

        String recoveredMsg = monitorInvalid("evt-b-2", "STREAM_LOST",
                "2026-12-16T10:01:00+08:00", "2026-12-16T10:00:00+08:00", "2026-12-16T10:01:00+08:00");
        Optional<HealthEvent> recovered = listener.process(recoveredMsg, "monitor.invalid", "B");
        assertTrue(recovered.isPresent());
        assertEquals(event.eventId(), recovered.get().eventId());
        assertEquals("RECOVERED", recovered.get().status());

        int events = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event", Integer.class);
        int logs = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event_log", Integer.class);
        assertTrue(listener.process("not-json", "monitor.invalid", "B").isEmpty());
        assertTrue(listener.process("{\"eventType\":\"monitor.invalid\"}", "monitor.invalid", "B").isEmpty());
        assertTrue(listener.process(healthNotice("evt-x", "EXPIRED", "2026-12-16T02:00:00Z", null),
                "monitor.invalid", "B").isEmpty());
        assertEquals(events, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event", Integer.class));
        assertEquals(logs, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event_log", Integer.class));
        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT source_module, health_type, status, room_id, trace_id FROM health_event WHERE event_id = ?",
                event.eventId());
        assertEquals("B", row.get("source_module"));
        assertEquals("STREAM_LOST", row.get("health_type"));
        assertEquals("RECOVERED", row.get("status"));
        assertEquals("R001", row.get("room_id"));
        assertEquals("a42f92b0-9d71-4bd4-82e4-8d3417340321", row.get("trace_id"));
    }
}
