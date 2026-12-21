package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ResourceAuditLogEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeErrorHandoverRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SourceFileRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TN-A-007（NFR-A-007）可追溯性验收测试（关联 STORY-71287463 / TASK-71287465）：
 * 连续执行 100 次跨类别变更操作（楼栋建档/启停、教室建档/临时关闭与恢复、布局发布、校历更新、开放规则升级、公告核验确认），
 * 核验 DB 与 A-API-22 审计追溯接口中每一条审计日志的 10 个关键字段完整率均达到 100%。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TraceabilityAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(TraceabilityAcceptanceTest.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> ALLOWED_EVENT_CATEGORIES = Set.of(
            "RESOURCE", "LAYOUT", "COLLECTION", "NOTICE_REVIEW", "RULE", "HEALTH_ALERT", "HANDOVER", "SECURITY"
    );

    @Autowired private MockMvc mockMvc;
    @Autowired private AcademicExcelProcessor excelProcessor;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private AcademicCalendarRepository calendarRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private NoticeDetailRepository detailRepository;
    @Autowired private SourceFileRepository sourceFileRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository eligibilityRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private NoticeErrorHandoverRepository handoverRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
    @Autowired private ResourceAuditLogRepository auditLogRepository;

    private final LocalDate targetDate = LocalDate.now(CAMPUS_ZONE);

    @BeforeEach
    void setUp() {
        handoverRepository.deleteAll();
        eligibilityRepository.deleteAll();
        scopeStateRepository.deleteAll();
        detailRepository.deleteAll();
        sourceFileRepository.deleteAll();
        noticeRepository.deleteAll();
        taskRepository.deleteAll();
        outboxEventRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
        auditLogRepository.deleteAll();
        seatPositionRepository.deleteAll();
        seatLayoutRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        calendarRepository.deleteAll();
        openingRuleRepository.deleteAll();

        OpeningRuleEntity baseRule = new OpeningRuleEntity();
        baseRule.setRuleVersion("RULE-2026-V1.0");
        baseRule.setVersionSeq(1);
        baseRule.setCurrent(true);
        baseRule.setSlotMappingJson("{}");
        baseRule.setValidityPolicyJson("{}");
        baseRule.setDisablePolicyJson("{}");
        baseRule.setChangeReason("可追溯性验收基线规则");
        baseRule.setCreatedBy("SYSTEM_INIT");
        openingRuleRepository.saveAndFlush(baseRule);
    }

    @Test
    void shouldRecordCompleteAuditLogsFor100WriteOperations_TN_A_007() throws Exception {
        List<ExpectedAudit> expectedCoreAudits = new ArrayList<>();
        List<ExpectedAudit> expectedUploadAudits = new ArrayList<>();
        int writeOperationCount = 0;

        // 1. 新增楼栋 B1 与教室 B1-A101（2 次写入 -> RESOURCE）
        String createBuildingTraceId = UUID.randomUUID().toString();
        MvcResult createBuildingRes = mockMvc.perform(post("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-trace-b1")
                        .header("X-Trace-Id", createBuildingTraceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"buildingId":"B1","buildingName":"博学楼1号楼","buildingType":"TEACHING","academicBuildingCode":"博1","campus":"南湖校区"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        long buildingVersion = readDataNode(createBuildingRes).path("version").asLong();
        expectedCoreAudits.add(new ExpectedAudit(createBuildingTraceId,
                "RESOURCE", "CREATE_BUILDING", "BUILDING", "B1"));
        writeOperationCount++;

        String createRoomTraceId = UUID.randomUUID().toString();
        MvcResult createRoomRes = mockMvc.perform(post("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-trace-room")
                        .header("X-Trace-Id", createRoomTraceId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId":"B1-A101","buildingId":"B1","floor":1,"roomNo":"A101","academicVenueName":"博1-A101","venueCategory":"公用多媒体"}
                                """))
                .andExpect(status().isOk())
                .andReturn();
        long roomVersion = readDataNode(createRoomRes).path("version").asLong();
        expectedCoreAudits.add(new ExpectedAudit(createRoomTraceId,
                "RESOURCE", "CREATE_CLASSROOM", "ROOM", "B1-A101"));
        writeOperationCount++;

        // 2. 24 次楼栋启停切换（1 + 1 + 24 = 26）
        for (int i = 1; i <= 24; i++) {
            boolean nextEnabled = (i % 2 == 0);
            String traceId = UUID.randomUUID().toString();
            MvcResult patchBRes = mockMvc.perform(patch("/api/v1/resource/buildings/B1")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "idem-trace-b1-patch-" + i)
                            .header("X-Trace-Id", traceId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "enabled", nextEnabled,
                                    "version", buildingVersion,
                                    "reason", "追溯压测第 " + i + " 次楼栋状态变更"
                            ))))
                    .andExpect(status().isOk())
                    .andReturn();
            buildingVersion = readDataNode(patchBRes).path("version").asLong();
            expectedCoreAudits.add(new ExpectedAudit(traceId, "RESOURCE",
                    nextEnabled ? "ENABLE_BUILDING" : "DISABLE_BUILDING", "BUILDING", "B1"));
            writeOperationCount++;
        }

        // 3. 24 次教室临时关闭/恢复切换（26 + 24 = 50）
        for (int i = 1; i <= 24; i++) {
            boolean nextClosed = (i % 2 == 1);
            String traceId = UUID.randomUUID().toString();
            Map<String, Object> patchBody = new LinkedHashMap<>();
            patchBody.put("temporarilyClosed", nextClosed);
            patchBody.put("version", roomVersion);
            if (nextClosed) {
                patchBody.put("closeReason", "追溯压测临时关闭 #" + i);
            }
            MvcResult patchRRes = mockMvc.perform(patch("/api/v1/resource/rooms/B1-A101")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "idem-trace-r-patch-" + i)
                            .header("X-Trace-Id", traceId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(patchBody)))
                    .andExpect(status().isOk())
                    .andReturn();
            roomVersion = readDataNode(patchRRes).path("version").asLong();
            expectedCoreAudits.add(new ExpectedAudit(traceId,
                    "RESOURCE", "PATCH_ROOM_STATUS", "ROOM", "B1-A101"));
            writeOperationCount++;
        }

        // 4. 10 次座位布局迭代发布（50 + 10 = 60 -> LAYOUT）
        Integer baseLayoutVersion = null;
        for (int v = 1; v <= 10; v++) {
            List<Map<String, Object>> seats = new ArrayList<>();
            for (int r = 1; r <= 2; r++) {
                for (int c = 1; c <= 2; c++) {
                    Map<String, Object> seat = new LinkedHashMap<>();
                    seat.put("posId", String.format("P-B1A101-V%02d-%02d%02d", v, r, c));
                    seat.put("row", r);
                    seat.put("col", c);
                    seat.put("x", BigDecimal.valueOf(0.20 + (c - 1) * 0.40).setScale(4, RoundingMode.HALF_UP));
                    seat.put("y", BigDecimal.valueOf(0.25 + (r - 1) * 0.45).setScale(4, RoundingMode.HALF_UP));
                    seat.put("prevPosId", baseLayoutVersion == null
                            ? null
                            : String.format("P-B1A101-V%02d-%02d%02d", baseLayoutVersion, r, c));
                    seats.add(seat);
                }
            }
            Map<String, Object> layoutReq = new LinkedHashMap<>();
            layoutReq.put("baseLayoutVersion", baseLayoutVersion);
            layoutReq.put("gridRows", 2);
            layoutReq.put("gridCols", 2);
            layoutReq.put("changeSummary", "可追溯性布局版本迭代 v" + v);
            layoutReq.put("seats", seats);

            String traceId = UUID.randomUUID().toString();
            MvcResult layoutRes = mockMvc.perform(post("/api/v1/resource/rooms/B1-A101/layouts")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "idem-trace-layout-" + v)
                            .header("X-Trace-Id", traceId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(layoutReq)))
                    .andExpect(status().isOk())
                    .andReturn();
            baseLayoutVersion = readDataNode(layoutRes).path("layoutVersion").asInt();
            expectedCoreAudits.add(new ExpectedAudit(traceId,
                    "RESOURCE", "PUBLISH_LAYOUT", "LAYOUT", "B1-A101:v" + v));
            writeOperationCount++;
        }

        // 5. 10 次校历配置维护（60 + 10 = 70 -> RESOURCE）
        for (int i = 0; i < 10; i++) {
            LocalDate calDate = targetDate.plusDays(i);
            String traceId = UUID.randomUUID().toString();
            mockMvc.perform(put("/api/v1/resource/calendars/" + calDate)
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "idem-trace-cal-" + i)
                            .header("X-Trace-Id", traceId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(Map.of(
                                    "termCode", "2026-2027-1",
                                    "academicWeek", 15 + (i / 7),
                                    "weekday", calDate.getDayOfWeek().getValue(),
                                    "dayType", "TEACHING_DAY",
                                    "collectionEnabled", true,
                                    "remark", "追溯测试校历 #" + i
                            ))))
                    .andExpect(status().isOk());
            expectedCoreAudits.add(new ExpectedAudit(traceId,
                    "RESOURCE", "CREATE_CALENDAR", "CALENDAR", calDate.toString()));
            writeOperationCount++;
        }

        // 6. 10 次开放规则版本升级（70 + 10 = 80 -> RULE）
        String currentRuleVersion = "RULE-2026-V1.0";
        for (int i = 1; i <= 10; i++) {
            String ruleTraceId = UUID.randomUUID().toString();
            String ruleBody = """
                    {
                      "baseVersion": "%s",
                      "reviewTimeoutMinutes": %d,
                      "prefetchHourLocal": 21,
                      "slotMapping": {
                        "doubleSlots": {
                          "1-2": {"slots": ["S1", "S2"]},
                          "3-4": {"slots": ["S3", "S4"]},
                          "5-6": {"slots": ["S5", "S6"]},
                          "7-8": {"slots": ["S7", "S8"]},
                          "9-10": {"slots": ["S9", "S10"]}
                        }
                      },
                      "validityPolicy": {"requireManualVerification": true},
                      "disablePolicy": {"reEvaluateOnRestore": true},
                      "changeReason": "可追溯规则升级第 %d 次"
                    }
                    """.formatted(currentRuleVersion, 40 + i, i);
            MvcResult ruleRes = mockMvc.perform(put("/api/v1/resource/opening-rules")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "idem-trace-rule-" + i)
                            .header("X-Trace-Id", ruleTraceId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(ruleBody))
                    .andExpect(status().isOk())
                    .andReturn();
            currentRuleVersion = readDataNode(ruleRes).path("ruleVersion").asText();
            expectedCoreAudits.add(new ExpectedAudit(ruleTraceId,
                    "RULE", "UPDATE_OPENING_RULE", "OPENING_RULE", currentRuleVersion));
            writeOperationCount++;
        }

        // 7. 20 次公告核验确认发布（80 + 20 = 100 -> NOTICE_REVIEW）
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15, targetDate.getDayOfWeek().getValue(),
                "B1", "公用多媒体", List.of(3, 4));
        String comparedNoticeVersion = null;
        for (int i = 1; i <= 20; i++) {
            byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博1", "公用多媒体",
                    List.of(new AcademicExcelProcessor.SampleRoomRow("博1-A101", String.valueOf(100 + i), "40", 1)));
            String uploadTraceId = UUID.randomUUID().toString();
            MvcResult upRes = mockMvc.perform(multipart("/api/v1/resource/notices")
                            .file(new MockMultipartFile("file", "raw-" + i + ".xlsx",
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "idem-trace-up-" + i)
                            .header("X-Trace-Id", uploadTraceId)
                            .param("sourceType", "ACADEMIC_EXCEL")
                            .param("date", targetDate.toString())
                            .param("capturedAt", targetDate.atTime(8, 0).plusMinutes(i).atZone(CAMPUS_ZONE).toOffsetDateTime().toString())
                            .param("scope", objectMapper.writeValueAsString(scope)))
                    .andExpect(status().isOk())
                    .andReturn();
            String noticeId = readDataNode(upRes).path("noticeId").asText();
            expectedUploadAudits.add(new ExpectedAudit(uploadTraceId,
                    "COLLECTION", "NOTICE_SOURCE_UPLOAD", "NOTICE", noticeId));

            String verifyTraceId = UUID.randomUUID().toString();
            Map<String, Object> verifyBody = new LinkedHashMap<>();
            verifyBody.put("action", "CONFIRM");
            verifyBody.put("reviewVersion", 1);
            verifyBody.put("comparedNoticeVersion", comparedNoticeVersion);
            MvcResult verRes = mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "idem-trace-ver-" + i)
                            .header("X-Trace-Id", verifyTraceId)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(verifyBody)))
                    .andExpect(status().isOk())
                    .andReturn();
            comparedNoticeVersion = readDataNode(verRes).path("noticeVersion").asText();
            expectedCoreAudits.add(new ExpectedAudit(verifyTraceId,
                    "NOTICE_REVIEW", "NOTICE_CONFIRM", "NOTICE", noticeId));
            writeOperationCount++;
        }

        Assertions.assertEquals(100, writeOperationCount, "本轮验收必须完整执行 100 次变更写操作");
        Assertions.assertEquals(100, expectedCoreAudits.size(), "应逐项记录 100 次核心写操作的审计期望");
        Assertions.assertEquals(20, expectedUploadAudits.size(), "应单独核算 20 次前置上传的审计期望");

        // 8. 数据库逐条校验：100 次核心操作 + 20 次前置上传 = 120 条审计日志，按 traceId 逐项对照动作与目标
        List<ResourceAuditLogEntity> dbLogs = auditLogRepository.findAll();
        Assertions.assertEquals(120, dbLogs.size(),
                "审计日志总数应为 100 次核心操作 + 20 次前置上传 = 120 条，实际=" + dbLogs.size());

        Set<String> seenCategories = new HashSet<>();
        Set<String> seenActionTypes = new HashSet<>();
        Set<String> seenTargetTypes = new HashSet<>();
        Map<String, ResourceAuditLogEntity> dbByTraceId = new HashMap<>();
        Map<String, ResourceAuditLogEntity> dbByAuditId = new HashMap<>();
        for (ResourceAuditLogEntity entry : dbLogs) {
            Assertions.assertFalse(isBlank(entry.getAuditId()), "auditId 缺失");
            Assertions.assertNull(dbByAuditId.put(entry.getAuditId(), entry),
                    "数据库存在重复 auditId: " + entry.getAuditId());
            Assertions.assertFalse(isBlank(entry.getTraceId()), "traceId 缺失");
            UUID.fromString(entry.getTraceId());
            Assertions.assertNull(dbByTraceId.put(entry.getTraceId(), entry),
                    "同一 traceId 对应多条审计日志: " + entry.getTraceId());
            Assertions.assertTrue(ALLOWED_EVENT_CATEGORIES.contains(entry.getEventCategory()),
                    "eventCategory 非法: " + entry.getEventCategory());
            seenCategories.add(entry.getEventCategory());
            Assertions.assertFalse(isBlank(entry.getActionType()), "actionType 缺失");
            seenActionTypes.add(entry.getActionType());
            Assertions.assertFalse(isBlank(entry.getTargetType()), "targetType 缺失");
            seenTargetTypes.add(entry.getTargetType());
            Assertions.assertFalse(isBlank(entry.getTargetId()), "targetId 缺失");
            Assertions.assertNotNull(entry.getResultCode(), "resultCode 缺失");
            Assertions.assertFalse(isBlank(entry.getOperatorId()), "operatorId 缺失");
            Assertions.assertFalse(isBlank(entry.getOperatorRole()), "operatorRole 缺失");
            Assertions.assertNotNull(entry.getCreatedAt(), "createdAt 缺失");
            Assertions.assertFalse(isBlank(entry.getAfterSnapshot()), "afterSnapshot 缺失");
        }

        // 按 traceId 逐项对照 100 次核心操作与 20 次前置上传，避免漏记/错记被总数掩盖
        List<ExpectedAudit> allExpectedAudits = new ArrayList<>(expectedCoreAudits);
        allExpectedAudits.addAll(expectedUploadAudits);
        Set<String> expectedTraceIds = new HashSet<>();
        for (ExpectedAudit expected : allExpectedAudits) {
            Assertions.assertTrue(expectedTraceIds.add(expected.traceId()),
                    "期望 traceId 重复: " + expected.traceId());
            ResourceAuditLogEntity actual = dbByTraceId.get(expected.traceId());
            Assertions.assertNotNull(actual, "缺少对应写操作的审计日志 traceId=" + expected.traceId()
                    + " action=" + expected.actionType());
            Assertions.assertEquals(expected.eventCategory(), actual.getEventCategory(),
                    "eventCategory 不一致 traceId=" + expected.traceId());
            Assertions.assertEquals(expected.actionType(), actual.getActionType(),
                    "actionType 不一致 traceId=" + expected.traceId());
            Assertions.assertEquals(expected.targetType(), actual.getTargetType(),
                    "targetType 不一致 traceId=" + expected.traceId());
            Assertions.assertEquals(expected.targetId(), actual.getTargetId(),
                    "targetId 不一致 traceId=" + expected.traceId());
        }
        Assertions.assertEquals(expectedTraceIds, dbByTraceId.keySet(),
                "审计日志 traceId 集合必须与 100 次核心操作 + 20 次前置上传一一对应");

        Assertions.assertTrue(seenCategories.containsAll(Set.of("RESOURCE", "COLLECTION", "NOTICE_REVIEW", "RULE")),
                "审计分类未完整覆盖预期类别: " + seenCategories);
        Assertions.assertTrue(seenTargetTypes.containsAll(Set.of("BUILDING", "ROOM", "LAYOUT", "CALENDAR", "OPENING_RULE", "NOTICE")),
                "审计目标类型未完整覆盖: " + seenTargetTypes);
        Assertions.assertTrue(seenActionTypes.containsAll(Set.of(
                        "CREATE_BUILDING", "DISABLE_BUILDING", "ENABLE_BUILDING",
                        "PATCH_ROOM_STATUS", "PUBLISH_LAYOUT", "CREATE_CALENDAR",
                        "UPDATE_OPENING_RULE", "NOTICE_CONFIRM")),
                "审计动作类型未完整覆盖: " + seenActionTypes);

        // 9. 通过 A-API-22 分页全量拉取，以 auditId 为键与数据库比较 ID 集合及对应字段
        int page = 1;
        int reportedTotal = -1;
        List<JsonNode> apiItems = new ArrayList<>();
        Map<String, JsonNode> apiByAuditId = new HashMap<>();
        while (true) {
            MvcResult auditRes = mockMvc.perform(get("/api/v1/resource/audit-logs")
                            .header("Authorization", "Bearer admin-token")
                            .param("page", String.valueOf(page))
                            .param("pageSize", "100"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.code").value(0))
                    .andReturn();
            JsonNode data = readDataNode(auditRes);
            if (reportedTotal < 0) {
                reportedTotal = data.path("total").asInt();
            }
            JsonNode itemsNode = data.path("items");
            if (!itemsNode.isArray() || itemsNode.isEmpty()) {
                break;
            }
            for (JsonNode item : itemsNode) {
                apiItems.add(item);
                String auditId = item.path("auditId").asText("");
                Assertions.assertFalse(auditId.isBlank(), "API auditId 缺失");
                Assertions.assertNull(apiByAuditId.put(auditId, item), "API 返回重复 auditId: " + auditId);
                Assertions.assertTrue(ALLOWED_EVENT_CATEGORIES.contains(item.path("eventCategory").asText("")),
                        "API eventCategory 非法");
                Assertions.assertFalse(item.path("actionType").asText("").isBlank(), "API actionType 缺失");
                Assertions.assertFalse(item.path("targetType").asText("").isBlank(), "API targetType 缺失");
                Assertions.assertFalse(item.path("targetId").asText("").isBlank(), "API targetId 缺失");
                Assertions.assertFalse(item.path("resultCode").isMissingNode() || item.path("resultCode").isNull(),
                        "API resultCode 缺失");
                Assertions.assertFalse(item.path("operatorId").asText("").isBlank(), "API operatorId 缺失");
                Assertions.assertFalse(item.path("operatorRole").asText("").isBlank(), "API operatorRole 缺失");
                UUID.fromString(item.path("traceId").asText(""));
                Assertions.assertFalse(item.path("afterSnapshot").isMissingNode() || item.path("afterSnapshot").isNull(),
                        "API afterSnapshot 缺失");
                Assertions.assertFalse(item.path("createdAt").asText("").isBlank(), "API createdAt 缺失");
            }
            if (apiItems.size() >= reportedTotal) {
                break;
            }
            page++;
        }

        Assertions.assertEquals(120, reportedTotal, "A-API-22 返回 total 应为 120");
        Assertions.assertEquals(120, apiItems.size(), "A-API-22 分页拉取条数应为 120");
        Assertions.assertEquals(dbByAuditId.keySet(), apiByAuditId.keySet(),
                "A-API-22 返回 auditId 集合应与数据库完全一致");
        for (Map.Entry<String, ResourceAuditLogEntity> entry : dbByAuditId.entrySet()) {
            JsonNode item = apiByAuditId.get(entry.getKey());
            Assertions.assertNotNull(item, "A-API-22 缺少数据库审计 auditId=" + entry.getKey());
            assertApiAuditMatchesDb(item, entry.getValue());
        }

        log.info("TN-A-007 可追溯性验收通过: 共执行 {} 次核心写操作 + 20 次前置上传，生成并逐项校验 {} 条审计日志，关键字段完整率 100%",
                writeOperationCount, dbLogs.size());
    }

    /**
     * 以 auditId 为键核对 A-API-22 返回项与数据库记录：ID、分类、动作、目标、结果、操作者、追踪号、时间与快照一致。
     */
    private void assertApiAuditMatchesDb(JsonNode item, ResourceAuditLogEntity db) throws Exception {
        String auditId = db.getAuditId();
        Assertions.assertEquals(db.getAuditId(), item.path("auditId").asText(), "API auditId 不一致");
        Assertions.assertEquals(db.getEventCategory(), item.path("eventCategory").asText(),
                "API eventCategory 不一致 auditId=" + auditId);
        Assertions.assertEquals(db.getActionType(), item.path("actionType").asText(),
                "API actionType 不一致 auditId=" + auditId);
        Assertions.assertEquals(db.getTargetType(), item.path("targetType").asText(),
                "API targetType 不一致 auditId=" + auditId);
        Assertions.assertEquals(db.getTargetId(), item.path("targetId").asText(),
                "API targetId 不一致 auditId=" + auditId);
        Assertions.assertEquals(db.getResultCode(), item.path("resultCode").asInt(),
                "API resultCode 不一致 auditId=" + auditId);
        Assertions.assertEquals(db.getOperatorId(), item.path("operatorId").asText(),
                "API operatorId 不一致 auditId=" + auditId);
        Assertions.assertEquals(db.getOperatorRole(), item.path("operatorRole").asText(),
                "API operatorRole 不一致 auditId=" + auditId);
        Assertions.assertEquals(db.getTraceId(), item.path("traceId").asText(),
                "API traceId 不一致 auditId=" + auditId);
        Assertions.assertEquals(
                db.getCreatedAt().truncatedTo(ChronoUnit.MILLIS),
                OffsetDateTime.parse(item.path("createdAt").asText()).toInstant().truncatedTo(ChronoUnit.MILLIS),
                "API createdAt 不一致 auditId=" + auditId);
        assertSnapshotEquals("beforeSnapshot", db.getBeforeSnapshot(), item.path("beforeSnapshot"), auditId);
        assertSnapshotEquals("afterSnapshot", db.getAfterSnapshot(), item.path("afterSnapshot"), auditId);
    }

    private void assertSnapshotEquals(String field, String dbSnapshot, JsonNode apiSnapshot, String auditId)
            throws Exception {
        if (isBlank(dbSnapshot)) {
            Assertions.assertTrue(apiSnapshot.isNull() || apiSnapshot.isMissingNode(),
                    "API " + field + " 应为 null auditId=" + auditId);
            return;
        }
        Assertions.assertFalse(apiSnapshot.isNull() || apiSnapshot.isMissingNode(),
                "API " + field + " 缺失 auditId=" + auditId);
        Assertions.assertEquals(objectMapper.readTree(dbSnapshot), apiSnapshot,
                "API " + field + " 与数据库不一致 auditId=" + auditId);
    }

    private record ExpectedAudit(String traceId, String eventCategory, String actionType,
                                 String targetType, String targetId) {
    }

    private JsonNode readDataNode(MvcResult result) throws Exception {
        return objectMapper.readTree(result.getResponse().getContentAsString()).path("data");
    }

    private boolean isBlank(String val) {
        return val == null || val.isBlank();
    }
}
