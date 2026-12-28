package cn.edu.cumt.campus.governance.application;

import cn.edu.cumt.campus.governance.domain.HealthSignal;
import cn.edu.cumt.campus.governance.domain.port.HealthPatrolProbe;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * HealthPatrolServiceTest 自动化测试类。
 */
@SpringBootTest
@ActiveProfiles("test")
@DisplayName("FR-E-009 健康定时巡检服务测试")
class HealthPatrolServiceTest {

    private final HealthDiagnosisService healthDiagnosisService;
    private final JdbcTemplate jdbcTemplate;
    private final Clock clock;

    @Autowired
    HealthPatrolServiceTest(
            HealthDiagnosisService healthDiagnosisService,
            JdbcTemplate jdbcTemplate,
            Clock clock
    ) {
        this.healthDiagnosisService = healthDiagnosisService;
        this.jdbcTemplate = jdbcTemplate;
        this.clock = clock;
    }

    @BeforeEach
    void resetState() {
        jdbcTemplate.update("DELETE FROM health_event_log");
        jdbcTemplate.update("DELETE FROM health_event");
    }

    private int eventCount() {
        Integer count = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM health_event", Integer.class);
        return count == null ? 0 : count;
    }

    private String eventStatus(String eventId) {
        return jdbcTemplate.queryForObject(
                "SELECT status FROM health_event WHERE event_id = ?", String.class, eventId);
    }

    private HealthSignal signal(String source, String type, String scopeKey, String roomId,
                                Instant occurredAt, Instant lastValidAt, Instant recoveredAt) {
        String scopeJson = "{\"roomId\":\"" + roomId + "\"}";
        return new HealthSignal(source, type, scopeKey, scopeJson, roomId, "HIGH",
                occurredAt, lastValidAt, recoveredAt, UUID.randomUUID().toString());
    }

    @Test
    @DisplayName("探针异常信号新增 OPEN，重复信号合并去重，恢复信号置 RECOVERED")
    void patrolCreatesMergesAndRecoversOpenEvent() {
        Instant now = clock.instant();
        AtomicReference<List<HealthSignal>> signals = new AtomicReference<>();
        HealthPatrolProbe probe = patrolNow -> signals.get();
        HealthPatrolService service = new HealthPatrolService(
                healthDiagnosisService, List.of(probe), clock);

        HealthSignal abnormal = signal("B", "STREAM_STOP", "room:B2-101", "B2-101",
                now.minusSeconds(5), now.minusSeconds(40), null);
        signals.set(List.of(abnormal));
        assertEquals(1, service.patrolOnce());
        assertEquals(1, eventCount());
        String eventId = jdbcTemplate.queryForObject(
                "SELECT event_id FROM health_event", String.class);
        assertEquals("OPEN", eventStatus(eventId));
        Integer dedupLogs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM health_event_log WHERE action = 'DETECT'", Integer.class);
        assertEquals(1, dedupLogs);

        signals.set(List.of(abnormal));
        service.patrolOnce();
        assertEquals(1, eventCount());
        Integer mergeLogs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM health_event_log WHERE action = 'DEDUP_MERGE'", Integer.class);
        assertEquals(1, mergeLogs);

        HealthSignal recovered = signal("B", "RECOVERED", "room:B2-101", "B2-101",
                now, now, now);
        signals.set(List.of(recovered));
        assertEquals(1, service.patrolOnce());
        assertEquals(1, eventCount());
        assertEquals("RECOVERED", eventStatus(eventId));
        Integer recoverLogs = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM health_event_log WHERE action = 'RECOVER'", Integer.class);
        assertEquals(1, recoverLogs);
    }

    @Test
    @DisplayName("探针异常被隔离且非法信号不影响其他有效信号")
    void patrolIsolatesProbeAndInvalidSignal() {
        Instant now = clock.instant();
        HealthPatrolProbe failingProbe = patrolNow -> {
            throw new IllegalStateException("probe unavailable");
        };
        HealthSignal invalid = new HealthSignal("B", "STREAM_STOP", "", "{}", null, null,
                now, now, null, null);
        HealthSignal valid = signal("B", "INFERENCE_FAILURE", "room:B2-102", "B2-102",
                now.minusSeconds(3), now.minusSeconds(30), null);
        HealthPatrolProbe mixedProbe = patrolNow -> List.of(invalid, valid);
        HealthPatrolService service = new HealthPatrolService(
                healthDiagnosisService, List.of(failingProbe, mixedProbe), clock);
        assertEquals(1, service.patrolOnce());
        assertEquals(1, eventCount());
    }

    @Test
    @DisplayName("未注册探针时巡检为空操作")
    void patrolWithoutProbesIsNoop() {
        HealthPatrolService service = new HealthPatrolService(
                healthDiagnosisService, List.of(), clock);
        assertEquals(0, service.patrolOnce());
        assertEquals(0, eventCount());
    }
}
