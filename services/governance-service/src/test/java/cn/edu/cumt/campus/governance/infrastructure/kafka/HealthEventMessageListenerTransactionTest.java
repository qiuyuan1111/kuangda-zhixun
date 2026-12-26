package cn.edu.cumt.campus.governance.infrastructure.kafka;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.HealthEvent;
import cn.edu.cumt.campus.governance.domain.port.InboxRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Clock;
import java.time.Instant;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("健康事件 Kafka 消费事务：失败回滚 inbox，重试成功，重复跳过")
class HealthEventMessageListenerTransactionTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private InboxRepository inboxRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Autowired
    private Clock clock;

    @MockBean
    private HealthDiagnosisService healthDiagnosisService;

    private HealthEventMessageListener listener;

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM inbox_event");
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
        listener = new HealthEventMessageListener(objectMapper, healthDiagnosisService, inboxRepository,
                transactionTemplate, clock, "test-group");
    }

    private String healthNotice(String eventId) {
        return "{"
                + "\"eventId\":\"" + eventId + "\","
                + "\"eventType\":\"health.notice\","
                + "\"schemaVersion\":1,"
                + "\"sourceModule\":\"A\","
                + "\"aggregateKey\":\"scope:南湖校区:B2:公用多媒体:2026-12-16:3-4\","
                + "\"aggregateVersion\":1,"
                + "\"occurredAt\":\"2026-12-16T02:00:00Z\","
                + "\"traceId\":\"550e8400-e29b-41d4-a716-446655440006\","
                + "\"payload\":{"
                + "\"healthType\":\"FETCH_FAILED\","
                + "\"scopeKey\":\"scope:南湖校区:B2:公用多媒体:2026-12-16:3-4\","
                + "\"scope\":{\"campus\":\"南湖校区\",\"buildingId\":\"B2\",\"venueCategory\":\"公用多媒体\","
                + "\"date\":\"2026-12-16\",\"periodPair\":\"3-4\",\"reason\":\"SOURCE_UNAVAILABLE\"},"
                + "\"taskId\":\"demo-task\","
                + "\"noticeId\":null,"
                + "\"occurredAt\":\"2026-12-16T02:00:00Z\""
                + "}}";
    }

    @Test
    @DisplayName("处理失败回滚 inbox 并抛出异常；重新投递成功后落库且重复事件跳过")
    void failedProcessingRollsBackInboxAndRetrySucceeds() {
        String message = healthNotice("evt-tx-1");

        doThrow(new ApiException(ErrorCode.CONFLICT))
                .when(healthDiagnosisService).recordSignalInTransaction(any());
        assertThrows(ApiException.class, () -> listener.process(message, "health.notice", "A"));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_event", Integer.class));

        HealthEvent stored = new HealthEvent(
                "evt-tx-1", "A", "FETCH_FAILED", "scope:南湖校区:B2:公用多媒体:2026-12-16:3-4",
                "{}", null, "ERROR", "OPEN",
                Instant.parse("2026-12-16T02:00:00Z"), Instant.parse("2026-12-16T02:00:01Z"),
                null, null, "550e8400-e29b-41d4-a716-446655440006", 1);
        doReturn(Optional.of(stored)).when(healthDiagnosisService).recordSignalInTransaction(any());

        Optional<HealthEvent> result = listener.process(message, "health.notice", "A");
        assertTrue(result.isPresent());
        assertEquals("evt-tx-1", result.get().eventId());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_event", Integer.class));

        doThrow(new AssertionError("duplicate event must not be reprocessed"))
                .when(healthDiagnosisService).recordSignalInTransaction(any());
        assertTrue(listener.process(message, "health.notice", "A").isEmpty());
        assertEquals(1, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM inbox_event", Integer.class));
    }
}
