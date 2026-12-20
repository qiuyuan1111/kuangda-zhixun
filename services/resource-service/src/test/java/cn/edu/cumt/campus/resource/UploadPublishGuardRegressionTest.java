package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor.SampleRoomRow;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 复审追加阻塞项回归测试：
 * 1) 未录入明细的公众号图片禁止确认发布，旧清单/逐室资格/事件不变；
 * 2) 采集上传校区必须与登记任务及楼栋归属一致，只改校区即拒绝且无写入；
 * 3) Idempotency-Key 请求摘要包含 roundId，同键改轮次返回 40901。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class UploadPublishGuardRegressionTest {

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AcademicExcelProcessor excelProcessor;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private NoticeDetailRepository noticeDetailRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository eligibilityRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
    @Autowired private ResourceAuditLogRepository auditLogRepository;
    @Autowired private SourceFileRepository sourceFileRepository;
    @Autowired private AcademicCalendarRepository calendarRepository;

    private final LocalDate targetDate = LocalDate.now(CAMPUS_ZONE);

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
        eligibilityRepository.deleteAll();
        sourceFileRepository.deleteAll();
        noticeDetailRepository.deleteAll();
        scopeStateRepository.deleteAll();
        noticeRepository.deleteAll();
        taskRepository.deleteAll();
        auditLogRepository.deleteAll();
        seatPositionRepository.deleteAll();
        seatLayoutRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        calendarRepository.deleteAll();
        openingRuleRepository.deleteAll();

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setReviewTimeoutMinutes(60);
        rule.setPrefetchHourLocal(21);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{\"expireAtSlotEnd\":false}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("上传与发布防护回归基线");
        rule.setCreatedBy("admin-resource-01");
        openingRuleRepository.saveAndFlush(rule);

        BuildingEntity b2 = new BuildingEntity();
        b2.setBuildingId("B2");
        b2.setBuildingName("博学楼2号楼");
        b2.setAcademicBuildingCode("博2");
        b2.setBuildingType("TEACHING");
        b2.setCampus("南湖校区");
        b2.setEnabled(true);
        buildingRepository.saveAndFlush(b2);

        ClassroomEntity room = new ClassroomEntity();
        room.setRoomId("B2-A302");
        room.setBuildingId("B2");
        room.setFloorNo((short) 3);
        room.setRoomNo("A302");
        room.setAcademicVenueName("博2-A302");
        room.setVenueCategory("公用多媒体");
        room.setEnabled(true);
        room.setTemporarilyClosed(false);
        classroomRepository.saveAndFlush(room);
    }

    @Test
    void shouldBlockPublishingWechatImageWithoutDetailsAndKeepOldEligibilityUnchanged() throws Exception {
        String academicNotice = uploadAcademic("IDEM-WX-BASE", targetDate.atTime(8, 0).atZone(CAMPUS_ZONE)
                .toOffsetDateTime().toString(), "南湖校区", List.of(3, 4), "博2-A302");
        confirm(academicNotice, "IDEM-WX-BASE-VER", null, 200);
        NoticeEntity published = noticeRepository.findByNoticeId(academicNotice).orElseThrow();
        String activeVersion = published.getNoticeVersion();
        long outboxBefore = outboxEventRepository.count();
        long eligibilityBefore = eligibilityRepository.count();
        RoomSlotEligibilityEntity eligBefore = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", targetDate, "3-4").orElseThrow();

        byte[] png = new byte[]{(byte) 0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A,
                0, 0, 0, 0, 0, 0, 0, 0};
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(3, 4));
        MvcResult up = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.png", "image/png", png))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-WX-IMAGE-NEW")
                        .param("sourceType", "WECHAT_IMAGE")
                        .param("date", targetDate.toString())
                        .param("capturedAt", targetDate.atTime(9, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString())
                        .param("scope", objectMapper.writeValueAsString(scope)))
                .andExpect(status().isOk())
                .andReturn();
        String wechatNotice = objectMapper.readTree(up.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();
        assertThat(noticeDetailRepository.findByNoticeIdOrderByRowNoAsc(wechatNotice)).isEmpty();

        confirm(wechatNotice, "IDEM-WX-IMAGE-VER", activeVersion, 40001);

        // 旧清单、逐室资格、范围状态与事件均不变
        assertThat(noticeRepository.findByNoticeId(academicNotice).orElseThrow().getStatus()).isEqualTo("PUBLISHED");
        assertThat(noticeRepository.findByNoticeId(academicNotice).orElseThrow().getNoticeVersion())
                .isEqualTo(activeVersion);
        assertThat(noticeRepository.findByNoticeId(wechatNotice).orElseThrow().getStatus())
                .isEqualTo("PENDING_REVIEW");
        NoticeScopeStateEntity state = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        "南湖校区", "B2", "公用多媒体", targetDate, "3-4").orElseThrow();
        assertThat(state.getActiveNoticeVersion()).isEqualTo(activeVersion);
        assertThat(state.getActiveNoticeId()).isEqualTo(academicNotice);
        assertThat(eligibilityRepository.count()).isEqualTo(eligibilityBefore);
        RoomSlotEligibilityEntity eligAfter = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", targetDate, "3-4").orElseThrow();
        assertThat(eligAfter.isListedAvailable()).isEqualTo(eligBefore.isListedAvailable()).isTrue();
        assertThat(eligAfter.getNoticeVersion()).isEqualTo(activeVersion);
        assertThat(outboxEventRepository.count()).isEqualTo(outboxBefore);
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"));
    }

    @Test
    void shouldRejectCollectorUploadWhenOnlyCampusChangedWithoutAnyWrites() throws Exception {
        String taskId = "TASK-CAMPUS-001";
        registerTask(taskId, "南湖校区");
        long noticeCountBefore = noticeRepository.count();
        long taskCountBefore = taskRepository.count();

        CollectionScope changed = new CollectionScope("2026-2027-1", "文昌校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(3, 4));
        uploadCollectorExpect(taskId, "IDEM-CAMPUS-CHANGED", changed, "文昌校区", 40001);

        assertThat(noticeRepository.count()).isEqualTo(noticeCountBefore);
        assertThat(taskRepository.count()).isEqualTo(taskCountBefore);
        CollectionTaskEntity task = taskRepository.findByTaskId(taskId).orElseThrow();
        assertThat(task.getStage()).isEqualTo("REGISTERED");
        assertThat(scopeStateRepository.count()).isZero();
        assertThat(eligibilityRepository.count()).isZero();

        // 楼栋归属正确但登记任务校区被写错时，上传同样应拒绝且无写入
        String task2 = "TASK-CAMPUS-002";
        registerTask(task2, "南湖校区");
        CollectionTaskEntity wrongTask = taskRepository.findByTaskId(task2).orElseThrow();
        wrongTask.setCampus("文昌校区");
        taskRepository.saveAndFlush(wrongTask);
        CollectionScope campusOk = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(3, 4));
        uploadCollectorExpect(task2, "IDEM-CAMPUS-TASK-MISMATCH", campusOk, "南湖校区", 40001);
        assertThat(noticeRepository.count()).isEqualTo(noticeCountBefore);
        assertThat(scopeStateRepository.count()).isZero();
    }

    @Test
    void shouldIncludeRoundIdInUploadRequestHashForIdempotency() throws Exception {
        List<SampleRoomRow> rows = List.of(new SampleRoomRow("博2-A302", "110", "40", 3));
        String capturedAt = targetDate.atTime(8, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(3, 4));
        String scopeJson = objectMapper.writeValueAsString(scope);
        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体", rows);

        MvcResult first = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-ROUND-HASH")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", capturedAt)
                        .param("scope", scopeJson)
                        .param("roundId", "MANUAL-R1"))
                .andExpect(status().isOk())
                .andReturn();
        String noticeId = objectMapper.readTree(first.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();

        // 同轮次同键重试 -> 返回原 noticeId
        MvcResult replay = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-ROUND-HASH")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", capturedAt)
                        .param("scope", scopeJson)
                        .param("roundId", "MANUAL-R1"))
                .andExpect(status().isOk())
                .andReturn();
        assertThat(objectMapper.readTree(replay.getResponse().getContentAsString())
                .path("data").path("noticeId").asText()).isEqualTo(noticeId);

        // 只改 roundId 复用同键 -> 请求摘要变化，40901，且不新增公告
        mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-ROUND-HASH")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", capturedAt)
                        .param("scope", scopeJson)
                        .param("roundId", "MANUAL-R2"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
        assertThat(noticeRepository.count()).isEqualTo(1);
        NoticeEntity saved = noticeRepository.findByNoticeId(noticeId).orElseThrow();
        assertThat(taskRepository.findByTaskId(saved.getTaskId()).orElseThrow().getRoundId()).isEqualTo("MANUAL-R1");
    }

    @Test
    void shouldRejectWhitespaceCampusAndMissingScopeFieldsWithoutSecondaryScopeOrEligibilityChange() throws Exception {
        String capturedAt = targetDate.atTime(8, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
        String baseNotice = uploadAcademic("IDEM-CAMPUS-NORMAL", capturedAt, "南湖校区", List.of(3, 4), "博2-A302");
        confirm(baseNotice, "IDEM-CAMPUS-NORMAL-VER", null, 200);
        NoticeEntity published = noticeRepository.findByNoticeId(baseNotice).orElseThrow();
        String activeVersion = published.getNoticeVersion();
        long noticeCountBefore = noticeRepository.count();
        long scopeCountBefore = scopeStateRepository.count();
        long outboxBefore = outboxEventRepository.count();
        long auditBefore = auditLogRepository.count();
        RoomSlotEligibilityEntity eligBefore = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", targetDate, "3-4").orElseThrow();

        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体",
                List.of(new SampleRoomRow("博2-A302", "60", "30", 3)));

        // 先发布正常校区清单；再用“校区名前多一个空格、采集时间相同、明细不同”的人工补传 -> 入口拒绝
        CollectionScope whitespaceCampus = new CollectionScope("2026-2027-1", " 南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(3, 4));
        mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-CAMPUS-WHITESPACE")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", capturedAt)
                        .param("scope", objectMapper.writeValueAsString(whitespaceCampus)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        assertThat(noticeRepository.count()).isEqualTo(noticeCountBefore);
        assertThat(scopeStateRepository.count()).isEqualTo(scopeCountBefore);
        assertThat(scopeStateRepository.findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                " 南湖校区", "B2", "公用多媒体", targetDate, "3-4")).isEmpty();
        assertThat(outboxEventRepository.count()).isEqualTo(outboxBefore);
        assertThat(auditLogRepository.count()).isEqualTo(auditBefore);
        NoticeScopeStateEntity state = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        "南湖校区", "B2", "公用多媒体", targetDate, "3-4").orElseThrow();
        assertThat(state.getActiveNoticeVersion()).isEqualTo(activeVersion);
        assertThat(state.getActiveNoticeId()).isEqualTo(baseNotice);
        RoomSlotEligibilityEntity eligAfter = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", targetDate, "3-4").orElseThrow();
        assertThat(eligAfter.isListedAvailable()).isTrue();
        assertThat(eligAfter.getNoticeVersion()).isEqualTo(activeVersion);
        assertThat(eligAfter.getCapturedAt()).isEqualTo(eligBefore.getCapturedAt());

        // 缺失 venueCategory / term 时返回 40001 而非 500
        List<String> missingFieldScopes = List.of(
                "{\"term\":\"2026-2027-1\",\"campus\":\"南湖校区\",\"week\":15,\"weekday\":4,"
                        + "\"buildingId\":\"B2\",\"periods\":[3,4]}",
                "{\"campus\":\"南湖校区\",\"week\":15,\"weekday\":4,\"buildingId\":\"B2\","
                        + "\"venueCategory\":\"公用多媒体\",\"periods\":[3,4]}");
        int idx = 0;
        for (String scopeJson : missingFieldScopes) {
            mockMvc.perform(multipart("/api/v1/resource/notices")
                            .file(new MockMultipartFile("file", "raw.xlsx",
                                    "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "IDEM-MISSING-SCOPE-" + (++idx))
                            .param("sourceType", "ACADEMIC_EXCEL")
                            .param("date", targetDate.toString())
                            .param("capturedAt", capturedAt)
                            .param("scope", scopeJson))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(40001));
        }
        assertThat(noticeRepository.count()).isEqualTo(noticeCountBefore);
        assertThat(scopeStateRepository.count()).isEqualTo(scopeCountBefore);
    }

    private String uploadAcademic(String idemKey, String capturedAt, String campus,
                                  List<Integer> periods, String rawVenueName) throws Exception {
        CollectionScope scope = new CollectionScope("2026-2027-1", campus, 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", periods);
        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体",
                List.of(new SampleRoomRow(rawVenueName, "110", "40", 3)));
        MvcResult result = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", idemKey)
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", capturedAt)
                        .param("scope", objectMapper.writeValueAsString(scope)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();
    }

    private void confirm(String noticeId, String idemKey, String comparedNoticeVersion,
                         int expectedBusinessCode) throws Exception {
        String body = objectMapper.writeValueAsString(new java.util.LinkedHashMap<String, Object>() {{
            put("action", "CONFIRM");
            put("reviewVersion", 1);
            put("comparedNoticeVersion", comparedNoticeVersion);
        }});
        var actions = mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                .header("Authorization", "Bearer admin-token")
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
        if (expectedBusinessCode == 200) {
            actions.andExpect(status().isOk());
        } else {
            actions.andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(expectedBusinessCode));
        }
    }

    private void registerTask(String taskId, String campus) throws Exception {
        String body = """
                {"taskId":"%s","roundId":"20261220-0800","triggerMode":"SCHEDULED","sourceType":"ACADEMIC_EXCEL",
                 "targetDate":"%s","scope":{"term":"2026-2027-1","campus":"%s","week":15,"weekday":%d,
                 "buildingId":"B2","venueCategory":"公用多媒体","periods":[3,4]}}
                """.formatted(taskId, targetDate, campus, targetDate.getDayOfWeek().getValue());
        mockMvc.perform(post("/api/v1/resource/collection-tasks")
                        .header("Authorization", "Bearer collector-token")
                        .header("Idempotency-Key", "idem-reg-" + taskId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk());
    }

    private void uploadCollectorExpect(String taskId, String idemKey, CollectionScope scope,
                                       String metaCampus, int expectedBusinessCode) throws Exception {
        byte[] raw = excelProcessor.buildStandardSampleWorkbook(metaCampus, "博2", "公用多媒体",
                List.of(new SampleRoomRow("博2-A302", "110", "40", 3)));
        String capturedAt = targetDate.atTime(8, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
        AcademicExcelProcessor.QueryInfoMeta meta = new AcademicExcelProcessor.QueryInfoMeta(
                taskId, targetDate.toString(), "2026-2027-1", 15, targetDate.getDayOfWeek().getValue(),
                metaCampus, "B2", "博2", "公用多媒体", "3-4", capturedAt, 1);
        byte[] annotated = excelProcessor.buildAnnotatedCopy(raw, meta);
        var actions = mockMvc.perform(multipart("/api/v1/resource/notices")
                .file(new MockMultipartFile("file", "raw.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                .file(new MockMultipartFile("annotatedFile", "annotated.xlsx",
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", annotated))
                .header("Authorization", "Bearer collector-token")
                .header("Idempotency-Key", idemKey)
                .param("sourceType", "ACADEMIC_EXCEL")
                .param("date", targetDate.toString())
                .param("capturedAt", capturedAt)
                .param("scope", objectMapper.writeValueAsString(scope))
                .param("taskId", taskId));
        if (expectedBusinessCode == 200) {
            actions.andExpect(status().isOk());
        } else {
            actions.andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(expectedBusinessCode));
        }
    }
}
