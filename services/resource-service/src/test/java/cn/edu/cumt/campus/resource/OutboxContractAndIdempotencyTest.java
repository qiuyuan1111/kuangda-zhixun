package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.outbox.OutboxKafkaRelay;
import cn.edu.cumt.campus.resource.infrastructure.outbox.ResourceOutboxPublisher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.PlatformTransactionManager;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class OutboxContractAndIdempotencyTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private ResourceOutboxPublisher outboxPublisher;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
    @Autowired private PlatformTransactionManager transactionManager;
    @Autowired private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        taskRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
    }

    @Test
    void testCollectionTaskIdempotencyAndHealthNoticeEnumCompliance() throws Exception {
        String createBody = """
                {
                  "taskId": "TASK-IDEM-001",
                  "roundId": "20261216-0800",
                  "triggerMode": "SCHEDULED",
                  "sourceType": "ACADEMIC_EXCEL",
                  "targetDate": "2026-12-16",
                  "scope": {
                    "term": "2026-2027-1",
                    "campus": "南湖校区",
                    "week": 15,
                    "weekday": 3,
                    "buildingId": "B1",
                    "venueCategory": "公用多媒体",
                    "periods": [3, 4]
                  }
                }
                """;

        // 缺少 Idempotency-Key -> 40001
        mockMvc.perform(post("/api/v1/resource/collection-tasks")
                        .header("Authorization", "Bearer collector-token")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 长度超过 64（合法 100 字符）的 Idempotency-Key 正常落库与重放
        String longKey = "K".repeat(100);
        mockMvc.perform(post("/api/v1/resource/collection-tasks")
                        .header("Authorization", "Bearer collector-token")
                        .header("Idempotency-Key", longKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskId").value("TASK-IDEM-001"));

        // 同键同内容重放成功
        mockMvc.perform(post("/api/v1/resource/collection-tasks")
                        .header("Authorization", "Bearer collector-token")
                        .header("Idempotency-Key", longKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.taskId").value("TASK-IDEM-001"));

        // 同键不同内容 -> 40901
        mockMvc.perform(post("/api/v1/resource/collection-tasks")
                        .header("Authorization", "Bearer collector-token")
                        .header("Idempotency-Key", longKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBody.replace("TASK-IDEM-001", "TASK-IDEM-002")))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));

        // A-API-18 上报 UPLOAD_FAILED 时，health.notice 的 healthType 必须是契约枚举 FETCH_FAILED
        mockMvc.perform(patch("/api/v1/resource/collection-tasks/TASK-IDEM-001/stage")
                        .header("Authorization", "Bearer collector-token")
                        .header("Idempotency-Key", "idem-stage-upload-fail-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"stage": "UPLOAD_FAILED", "uploadAttemptCount": 1, "errorMessage": "timeout"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.stage").value("UPLOAD_FAILED"));

        List<OutboxEventEntity> healthEvents = outboxEventRepository.findByEventType("health.notice");
        assertThat(healthEvents).hasSize(1);
        JsonNode healthEnv = objectMapper.readTree(healthEvents.get(0).getPayloadJson());
        Set<String> allowedHealthTypes = Set.of(
                "NO_NOTICE", "EXPIRED", "FETCH_FAILED", "ROW_COUNT_MISMATCH",
                "PARSE_FAILED", "REVIEW_OVERDUE", "RECOVERED");
        assertThat(allowedHealthTypes).contains(healthEnv.get("payload").get("healthType").asText());
    }

    @Test
    @SuppressWarnings("unchecked")
    void testEligibilityOutboxSchemaComplianceAndKafkaRelay() throws Exception {
        outboxPublisher.publishRoomEligibilityChanged(
                "NOTICE", "B1", null, "南湖校区", "公用多媒体",
                LocalDate.of(2026, 12, 16), "3-4", null,
                2L, "公告人工核验生效", Instant.now(), UUID.randomUUID().toString()
        );

        List<OutboxEventEntity> events = outboxEventRepository.findByEventType("room.eligibility.changed");
        assertThat(events).hasSize(1);
        JsonNode env = objectMapper.readTree(events.get(0).getPayloadJson());
        JsonNode payload = env.get("payload");
        assertThat(payload.get("scopeType").asText()).isEqualTo("NOTICE");
        assertThat(payload.get("date").asText()).isEqualTo("2026-12-16");
        assertThat(payload.get("slot").asText()).isEqualTo("3-4");
        assertThat(payload.has("scope")).isTrue();
        // 严格遵守 additionalProperties: false，禁止多余字段
        assertThat(payload.has("campus")).isFalse();
        assertThat(payload.has("venueCategory")).isFalse();
        assertThat(payload.has("periodPair")).isFalse();
        assertThat(payload.has("noticeId")).isFalse();
        assertThat(payload.has("noticeVersion")).isFalse();

        // 验证 OutboxKafkaRelay（无长事务认领+发送+更新）将 PENDING 更新为 SENT
        KafkaTemplate<String, String> mockKafka = Mockito.mock(KafkaTemplate.class);
        Mockito.when(mockKafka.send(anyString(), anyString(), anyString()))
                .thenReturn(CompletableFuture.completedFuture(Mockito.mock(SendResult.class)));
        OutboxKafkaRelay relay = new OutboxKafkaRelay(outboxEventRepository, mockKafka, transactionManager);
        int dispatched = relay.pollAndDispatch();
        assertThat(dispatched).isEqualTo(1);
        OutboxEventEntity updated = outboxEventRepository.findById(events.get(0).getId()).orElseThrow();
        assertThat(updated.getPublishStatus()).isEqualTo("SENT");
        assertThat(updated.getPublishedAt()).isNotNull();

        // 伪造 .png 魔数校验必须返回 40001
        MockMultipartFile spoofedPng = new MockMultipartFile(
                "file", "fake.png", "image/png", "not-a-real-png-content".getBytes(StandardCharsets.UTF_8));
        mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(spoofedPng)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-spoofed-png-1")
                        .param("sourceType", "WECHAT_IMAGE")
                        .param("date", "2026-12-16")
                        .param("capturedAt", "2026-12-16T08:00:00+08:00")
                        .param("scope", "{\"term\":\"2026-2027-1\",\"campus\":\"南湖校区\",\"week\":15,\"weekday\":3,\"buildingId\":\"B1\",\"venueCategory\":\"公用多媒体\",\"periods\":[3,4]}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }
}
