package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeDetailRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OutboxEventRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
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
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * PR 2 验收测试：覆盖 IF-A-10a/b/c/d 与 IF-A-07b（TC-A-006 / 013 / 017 / 019 / 027 / 028）。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NoticeReviewIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AcademicExcelProcessor excelProcessor;

    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private NoticeDetailRepository noticeDetailRepository;
    @Autowired private SourceFileRepository sourceFileRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository eligibilityRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;

    private static final LocalDate TEST_DATE = LocalDate.of(2026, 12, 16);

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
        seatLayoutRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        openingRuleRepository.deleteAll();

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setReviewTimeoutMinutes(60);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("init");
        rule.setCreatedBy("admin-resource-01");
        openingRuleRepository.save(rule);

        BuildingEntity b2 = new BuildingEntity();
        b2.setBuildingId("B2");
        b2.setBuildingName("博学楼2号楼");
        b2.setAcademicBuildingCode("博2");
        b2.setBuildingType("TEACHING");
        b2.setCampus("南湖校区");
        buildingRepository.save(b2);

        ClassroomEntity r1 = new ClassroomEntity();
        r1.setRoomId("B2-A302");
        r1.setBuildingId("B2");
        r1.setFloorNo((short) 3);
        r1.setRoomNo("A302");
        r1.setAcademicVenueName("博2-A302");
        r1.setVenueCategory("公用多媒体");
        r1.setCurrentLayoutVersion(1);
        classroomRepository.save(r1);

        SeatLayoutEntity layout = new SeatLayoutEntity();
        layout.setRoomId("B2-A302");
        layout.setLayoutVersion(1);
        layout.setCapacity(108);
        layout.setGridRows(9);
        layout.setGridCols(12);
        seatLayoutRepository.save(layout);
    }

    @Test
    void shouldFixErrorRowVerifyPublishAndDownloadOriginal_TC_A_006_027() throws Exception {
        String noticeId = uploadSample("2026-12-16T08:00:00+08:00", List.of(3, 4),
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "", "40", 3)),
                "IDEM-UP-ERR-1");

        // IF-A-10a 查待审列表
        mockMvc.perform(get("/api/v1/resource/notices")
                        .header("Authorization", "Bearer admin-token")
                        .param("status", "PENDING_REVIEW"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1));

        // 有错误行确认 -> 40001
        mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VERIFY-ERR-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // IF-A-10b + IF-A-10d 修正草稿（带 Idempotency-Key 与重试重放）
        MvcResult detailRes = mockMvc.perform(get("/api/v1/resource/notices/" + noticeId)
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andReturn();
        String rowId = objectMapper.readTree(detailRes.getResponse().getContentAsString())
                .path("data").path("rows").get(0).path("rowId").asText();

        mockMvc.perform(patch("/api/v1/resource/notices/" + noticeId + "/rows/" + rowId)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-PATCH-ROW-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewVersion\":1,\"correctionReason\":\"补齐座位数\",\"academicSeatCount\":110}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewVersion").value(2))
                .andExpect(jsonPath("$.data.unresolvedErrorCount").value(0));

        // IF-A-10d 同键重试应重放首次成功结果而非返回 40901
        mockMvc.perform(patch("/api/v1/resource/notices/" + noticeId + "/rows/" + rowId)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-PATCH-ROW-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"academicSeatCount\":110,\"correctionReason\":\"补齐座位数\",\"reviewVersion\":1}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewVersion").value(2));

        // 旧 reviewVersion -> 40901；漏传 comparedNoticeVersion -> 40001
        mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VERIFY-STALE-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));

        mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VERIFY-NOCMP-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":2}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 确认发布成功并校验 Outbox 信封（R04 + room_eligibility_changed.json）
        mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VERIFY-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":2,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"));

        // IF-A-07b 同键（不同 JSON 键序）重放应返回首次 PUBLISHED 结果，不返回 40901
        mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VERIFY-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"comparedNoticeVersion\":null,\"reviewVersion\":2,\"action\":\"CONFIRM\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"));

        RoomSlotEligibilityEntity rse = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", TEST_DATE, "3-4").orElseThrow();
        assertThat(rse.isListedAvailable()).isTrue();

        List<OutboxEventEntity> evts = outboxEventRepository.findByEventType("room.eligibility.changed");
        assertThat(evts).isNotEmpty();
        assertThat(evts.get(0).getTopicName()).isEqualTo("campus.room.eligibility.changed.v1");
        JsonNode env = objectMapper.readTree(evts.get(0).getPayloadJson());
        assertThat(env.path("schemaVersion").asInt()).isEqualTo(1);
        assertThat(env.path("sourceModule").asText()).isEqualTo("A");
        JsonNode payload = env.path("payload");
        assertThat(payload.path("scopeType").asText()).isEqualTo("NOTICE");
        assertThat(payload.path("date").asText()).isEqualTo("2026-12-16");
        assertThat(payload.path("slot").asText()).isEqualTo("3-4");
        assertThat(payload.has("campus")).isFalse();
        assertThat(payload.has("venueCategory")).isFalse();
        assertThat(payload.has("periodPair")).isFalse();

        // IF-A-10c 授权下载原件 & 不存在公告返回 404
        mockMvc.perform(get("/api/v1/resource/notices/" + noticeId + "/original")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(header().exists("Content-Disposition"));

        mockMvc.perform(get("/api/v1/resource/notices/NTC-NOT-EXISTS/original")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));
    }

    @Test
    void shouldRejectOldOverwriteAndRevokeOnZeroEmptyList_TC_A_013_017_028() throws Exception {
        String n0800 = uploadSample("2026-12-16T08:00:00+08:00", List.of(3, 4),
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)),
                "IDEM-UP-0800");
        MvcResult pubRes = mockMvc.perform(post("/api/v1/resource/notices/" + n0800 + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VER-0800")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isOk())
                .andReturn();
        String ver0800 = objectMapper.readTree(pubRes.getResponse().getContentAsString())
                .path("data").path("noticeVersion").asText();

        // 晚传前晚旧件 -> 防旧覆盖 40901
        String nOld = uploadSample("2026-12-15T21:00:00+08:00", List.of(3, 4),
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)),
                "IDEM-UP-2100-OLD");
        mockMvc.perform(post("/api/v1/resource/notices/" + nOld + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VER-OLD-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":\"" + ver0800 + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));

        // 采集身份越权驳回 -> 40301；管理员驳回 -> REJECTED
        mockMvc.perform(post("/api/v1/resource/notices/" + nOld + "/verify")
                        .header("Authorization", "Bearer collector-token")
                        .header("Idempotency-Key", "IDEM-VER-REJ-FORBID")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"REJECT\",\"reviewVersion\":1}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        mockMvc.perform(post("/api/v1/resource/notices/" + nOld + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VER-REJ-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"REJECT\",\"reviewVersion\":1,\"remark\":\"旧件作废\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));

        // 09:00 合法 0 间空表发布 -> 撤下 3-4 节覆盖（listedAvailable = false）
        String nEmpty = uploadSample("2026-12-16T09:00:00+08:00", List.of(3, 4), List.of(), "IDEM-UP-0900-EMPTY");
        mockMvc.perform(post("/api/v1/resource/notices/" + nEmpty + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-VER-EMPTY-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":\"" + ver0800 + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"));

        RoomSlotEligibilityEntity rseAfter = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", TEST_DATE, "3-4").orElseThrow();
        assertThat(rseAfter.isListedAvailable()).isFalse();

        // 跨公告连续发布同一 scope：事件 aggregateVersion/businessVersion 与 payload.version 必须使用范围级单调水位（v2 > v1 >= 1），不得因新公告归 1
        String expectedScopeKey = "scope:南湖校区:B2:公用多媒体:" + TEST_DATE + ":3-4";
        List<OutboxEventEntity> scopeEvents = outboxEventRepository.findByEventType("room.eligibility.changed").stream()
                .filter(e -> expectedScopeKey.equals(e.getBusinessKey()))
                .sorted(java.util.Comparator.comparing(OutboxEventEntity::getId))
                .toList();
        assertThat(scopeEvents).hasSize(2);
        long v1 = scopeEvents.get(0).getBusinessVersion();
        long v2 = scopeEvents.get(1).getBusinessVersion();
        assertThat(v1).isGreaterThanOrEqualTo(1L);
        assertThat(v2).isGreaterThan(v1);
        JsonNode env1 = objectMapper.readTree(scopeEvents.get(0).getPayloadJson());
        JsonNode env2 = objectMapper.readTree(scopeEvents.get(1).getPayloadJson());
        assertThat(env1.path("aggregateKey").asText()).isEqualTo(expectedScopeKey);
        assertThat(env1.path("aggregateVersion").asLong()).isEqualTo(v1);
        assertThat(env1.path("payload").path("version").asLong()).isEqualTo(v1);
        assertThat(env2.path("aggregateKey").asText()).isEqualTo(expectedScopeKey);
        assertThat(env2.path("aggregateVersion").asLong()).isEqualTo(v2);
        assertThat(env2.path("payload").path("version").asLong()).isEqualTo(v2);

        // 严格校验 IF-A-07b reviewVersion 必须为正整数（拒绝小数截断、字符串强转、非正数及 int 溢出）
        String pendingId = uploadSample("2026-12-16T10:00:00+08:00", List.of(3, 4),
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)), "IDEM-UP-1000-BADVER");
        String detailJson = mockMvc.perform(get("/api/v1/resource/notices/" + pendingId)
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        String firstRowId = objectMapper.readTree(detailJson).path("data").path("rows").get(0).path("rowId").asText();

        for (String badVer : List.of("1.5", "\"1\"", "0", "-1", "2147483648")) {
            mockMvc.perform(post("/api/v1/resource/notices/" + pendingId + "/verify")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "IDEM-BAD-VER-" + badVer.hashCode())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"action\":\"CONFIRM\",\"reviewVersion\":" + badVer
                                    + ",\"comparedNoticeVersion\":\"NTC-ANY\"}"))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(40001));
        }
        assertThat(noticeRepository.findByNoticeId(pendingId).orElseThrow().getStatus()).isEqualTo("PENDING_REVIEW");

        // IF-A-10d 同样拒绝小数 reviewVersion: 1.5、未知字段、可空性违例及超长字段（256/129/65），拒绝后 reviewVersion 保持不变
        int verBeforeBadPatch = noticeRepository.findByNoticeId(pendingId).orElseThrow().getReviewVersion();
        for (String badPatchBody : List.of(
                "{\"reviewVersion\":1.5,\"correctionReason\":\"测试小数版本号拦截\"}",
                "{\"reviewVersion\":1,\"correctionReason\":\"" + "c".repeat(256) + "\"}",
                "{\"reviewVersion\":1,\"correctionReason\":\"超长场地名\",\"draftVenueName\":\"" + "v".repeat(129) + "\"}",
                "{\"reviewVersion\":1,\"correctionReason\":\"场地名不可为null\",\"draftVenueName\":null}",
                "{\"reviewVersion\":1,\"correctionReason\":\"超长教室ID\",\"matchedRoomId\":\"" + "r".repeat(65) + "\"}",
                "{\"reviewVersion\":1,\"correctionReason\":\"座位数不可为null\",\"academicSeatCount\":null}",
                "{\"reviewVersion\":1,\"correctionReason\":\"禁止未知字段\",\"unexpectedExtra\":\"x\"}"
        )) {
            mockMvc.perform(patch("/api/v1/resource/notices/" + pendingId + "/rows/" + firstRowId)
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "IDEM-PATCH-BAD-" + badPatchBody.hashCode())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(badPatchBody))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(40001));
        }
        assertThat(noticeRepository.findByNoticeId(pendingId).orElseThrow().getReviewVersion())
                .isEqualTo(verBeforeBadPatch);

        // IF-A-10d 临界长度（correctionReason=255、draftVenueName=128、matchedRoomId=null）合法通过
        mockMvc.perform(patch("/api/v1/resource/notices/" + pendingId + "/rows/" + firstRowId)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-PATCH-BOUNDARY-OK")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewVersion\":1,\"correctionReason\":\"" + "c".repeat(255)
                                + "\",\"draftVenueName\":\"" + "v".repeat(128) + "\",\"matchedRoomId\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reviewVersion").value(verBeforeBadPatch + 1));

        // IF-A-10a 大页码分页不发生 int 乘法溢出
        mockMvc.perform(get("/api/v1/resource/notices")
                        .header("Authorization", "Bearer admin-token")
                        .param("page", "100000000")
                        .param("pageSize", "100"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items").isEmpty());
    }

    private String uploadSample(String capturedAt, List<Integer> periods,
                                List<AcademicExcelProcessor.SampleRoomRow> rows,
                                String idemKey) throws Exception {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15, 3, "B2", "公用多媒体", periods);
        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体", rows);
        MockMultipartFile file = new MockMultipartFile("file", "raw.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw);

        MvcResult res = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(file)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", idemKey)
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", TEST_DATE.toString())
                        .param("capturedAt", capturedAt)
                        .param("scope", objectMapper.writeValueAsString(scope)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();
    }
}
