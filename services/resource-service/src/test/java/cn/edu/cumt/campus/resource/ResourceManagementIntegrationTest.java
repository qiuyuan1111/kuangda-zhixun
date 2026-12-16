package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.outbox.ResourceOutboxPublisher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ResourceManagementIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BuildingRepository buildingRepository;

    @Autowired
    private ClassroomRepository classroomRepository;

    @Autowired
    private SeatLayoutRepository seatLayoutRepository;

    @Autowired
    private SeatPositionRepository seatPositionRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private ResourceAuditLogRepository auditLogRepository;

    @Autowired
    private IdempotencyRecordRepository idempotencyRecordRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void setUp() {
        seatPositionRepository.deleteAll();
        seatLayoutRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        outboxEventRepository.deleteAll();
        auditLogRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
    }

    @Test
    void testBuildingAndRoomCrudAndR12OptimisticLockAndIfA12() throws Exception {
        // A-API-13: 创建教学楼 B2（带幂等键）
        String createBuildingBody = """
                {
                  "buildingId": "B2",
                  "buildingName": "博学楼2号楼",
                  "buildingType": "TEACHING",
                  "academicBuildingCode": "博2",
                  "campus": "南湖校区"
                }
                """;
        mockMvc.perform(post("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-b2-create-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBuildingBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.buildingId").value("B2"))
                .andExpect(jsonPath("$.data.version").value(1));

        // 幂等重试返回原结果
        mockMvc.perform(post("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-b2-create-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(createBuildingBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildingId").value("B2"));

        // IF-A-08 R12: 缺少 version 返回 40001
        mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-b2-patch-missing-v")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled": false, "reason": "缺少版本号"}
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // IF-A-08 R12: version 不匹配返回 40901
        mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-b2-patch-bad-v")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled": false, "version": 99, "reason": "版本号冲突"}
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));

        // IF-A-08: 正确停用楼栋 -> version 升至 2，并写 Outbox
        mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-b2-disable-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"enabled": false, "version": 1, "reason": "期末考试整楼封楼"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.enabled").value(false))
                .andExpect(jsonPath("$.data.version").value(2));

        // IF-A-12: 非管理员（SERVICE_C）传 includeDisabled=true 返回 40301；SERVICE_D 访问 IF-A-12 返回 40301
        mockMvc.perform(get("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer service-c-token")
                        .param("includeDisabled", "true"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        mockMvc.perform(get("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer service-d-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // IF-A-12: 管理员传 includeDisabled=true 可看到已停用楼栋
        mockMvc.perform(get("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer admin-token")
                        .param("includeDisabled", "true"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].buildingId").value("B2"));

        // A-API-14: 新增教室
        mockMvc.perform(post("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-room-create-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "roomId": "B2-A302",
                                  "buildingId": "B2",
                                  "floor": 3,
                                  "roomNo": "A302",
                                  "academicVenueName": "博2-A302",
                                  "venueCategory": "公用多媒体"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roomId").value("B2-A302"))
                .andExpect(jsonPath("$.data.version").value(1));

        // IF-A-09: 教室临时关闭
        mockMvc.perform(patch("/api/v1/resource/rooms/B2-A302")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-room-close-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "temporarilyClosed": true,
                                  "closeReason": "多媒体投影仪检修",
                                  "version": 1
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.temporarilyClosed").value(true))
                .andExpect(jsonPath("$.data.version").value(2));
    }

    @Test
    void testLayoutVersioningAndOutboxAndStudentForbidden() throws Exception {
        // 先创建楼栋与教室
        mockMvc.perform(post("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-b1-layout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"buildingId": "B1", "buildingName": "博学楼1号楼", "buildingType": "TEACHING"}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-r1-layout")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "roomId": "B1-A203",
                                  "buildingId": "B1",
                                  "floor": 2,
                                  "roomNo": "A203",
                                  "academicVenueName": "博1-A203",
                                  "venueCategory": "公用多媒体"
                                }
                                """))
                .andExpect(status().isOk());

        // A-API-16: 发布 v1 首版无编号布局
        mockMvc.perform(post("/api/v1/resource/rooms/B1-A203/layouts")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-layout-v1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "baseLayoutVersion": null,
                                  "gridRows": 2,
                                  "gridCols": 2,
                                  "changeSummary": "首版2座布局",
                                  "seats": [
                                    {"posId": "P-B1A203-V1-0101", "row": 1, "col": 1, "x": 0.1, "y": 0.2, "prevPosId": null},
                                    {"posId": "P-B1A203-V1-0102", "row": 1, "col": 2, "x": 0.5, "y": 0.2, "prevPosId": null}
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.layoutVersion").value(1))
                .andExpect(jsonPath("$.data.capacity").value(2));

        // A-API-16: 升版 v2，旧版 v1 归档不覆盖
        mockMvc.perform(post("/api/v1/resource/rooms/B1-A203/layouts")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-layout-v2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "baseLayoutVersion": 1,
                                  "gridRows": 2,
                                  "gridCols": 2,
                                  "changeSummary": "新增第二排1座",
                                  "seats": [
                                    {"posId": "P-B1A203-V2-0101", "row": 1, "col": 1, "x": 0.1, "y": 0.2, "prevPosId": "P-B1A203-V1-0101"},
                                    {"posId": "P-B1A203-V2-0102", "row": 1, "col": 2, "x": 0.5, "y": 0.2, "prevPosId": "P-B1A203-V1-0102"},
                                    {"posId": "P-B1A203-V2-0201", "row": 2, "col": 1, "x": 0.1, "y": 0.6, "prevPosId": null}
                                  ]
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.layoutVersion").value(2))
                .andExpect(jsonPath("$.data.capacity").value(3));

        // IF-A-03: 学生与 SERVICE_C 均禁止访问含 posId 的布局接口
        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/layout")
                        .header("Authorization", "Bearer student-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/layout")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // IF-A-03: SERVICE_D 按 version=1 仍可追溯历史版本
        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/layout")
                        .header("Authorization", "Bearer service-d-token")
                        .param("version", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.layoutVersion").value(1))
                .andExpect(jsonPath("$.data.seats", hasSize(2)));

        // A-API-15: 布局版本历史返回 v2(PUBLISHED) 与 v1(ARCHIVED)
        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/layouts")
                        .header("Authorization", "Bearer service-d-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(2)))
                .andExpect(jsonPath("$.data.items[0].layoutVersion").value(2))
                .andExpect(jsonPath("$.data.items[0].status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.items[1].layoutVersion").value(1))
                .andExpect(jsonPath("$.data.items[1].status").value("ARCHIVED"));

        // 校验 Outbox 写入的 campus.layout.changed.v1 信封严格符合 R04 & AsyncAPI
        List<OutboxEventEntity> layoutEvents = outboxEventRepository.findAll().stream()
                .filter(e -> ResourceOutboxPublisher.TOPIC_LAYOUT_CHANGED.equals(e.getTopicName()))
                .toList();
        assertThat(layoutEvents).hasSize(2);
        JsonNode envelope = objectMapper.readTree(layoutEvents.get(1).getPayloadJson());
        assertThat(envelope.get("eventType").asText()).isEqualTo("layout.changed");
        assertThat(envelope.get("schemaVersion").asInt()).isEqualTo(1);
        assertThat(envelope.get("sourceModule").asText()).isEqualTo("A");
        assertThat(envelope.get("payload").get("roomId").asText()).isEqualTo("B1-A203");
        assertThat(envelope.get("payload").get("layoutVersion").asInt()).isEqualTo(2);
    }
}
