package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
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
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 方案 A 只读 Agent 业务工具接口集成测试（A-API-25 ~ A-API-28）：
 * 覆盖权限隔离、筛选逻辑、结构化异常摘要、脱敏无 posId / 无幂等键、零写入与既有冻结接口隔离。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AgentToolIntegrationTest {

    private static final LocalDate DAY_1 = LocalDate.of(2026, 12, 27);
    private static final LocalDate DAY_2 = LocalDate.of(2026, 12, 28);

    @Autowired private MockMvc mockMvc;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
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
        openingRuleRepository.deleteAll();

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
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
        b2.setEnabled(true);
        buildingRepository.save(b2);

        ClassroomEntity room204 = new ClassroomEntity();
        room204.setRoomId("B2-B204");
        room204.setBuildingId("B2");
        room204.setFloorNo((short) 2);
        room204.setRoomNo("B204");
        room204.setAcademicVenueName("博2-B204");
        room204.setVenueCategory("公用多媒体");
        room204.setCurrentLayoutVersion(2);
        classroomRepository.save(room204);

        ClassroomEntity room305 = new ClassroomEntity();
        room305.setRoomId("B2-A305");
        room305.setBuildingId("B2");
        room305.setFloorNo((short) 3);
        room305.setRoomNo("A305");
        room305.setAcademicVenueName("博2-A305");
        room305.setVenueCategory("公用多媒体");
        classroomRepository.save(room305);

        SeatLayoutEntity layout = new SeatLayoutEntity();
        layout.setRoomId("B2-B204");
        layout.setLayoutVersion(2);
        layout.setCapacity(6);
        layout.setGridRows(2);
        layout.setGridCols(5);
        layout.setStatus("PUBLISHED");
        layout.setChangeSummary("对齐三区两过道布局");
        layout.setPublishedBy("admin-resource-01");
        layout.setPublishedAt(Instant.parse("2026-12-27T01:00:00Z"));
        layout.setUpdatedAt(Instant.parse("2026-12-27T01:05:00Z"));
        seatLayoutRepository.save(layout);

        // 三区两过道：占列 1, 3, 5；过道列 2, 4
        int[] cols = {1, 3, 5};
        for (int r = 1; r <= 2; r++) {
            for (int c : cols) {
                SeatPositionEntity pos = new SeatPositionEntity();
                pos.setRoomId("B2-B204");
                pos.setLayoutVersion(2);
                pos.setPosId("SECRET-POS-R" + r + "C" + c);
                pos.setRowNo(r);
                pos.setColNo(c);
                pos.setCoordX(BigDecimal.valueOf(c * 0.15));
                pos.setCoordY(BigDecimal.valueOf(r * 0.25));
                seatPositionRepository.save(pos);
            }
        }

        CollectionTaskEntity taskOk = createTask("TASK-OK-1", "20261227-0800", "ACADEMIC_EXCEL",
                DAY_1, "B2", "3-4", "PARSED", "SECRET-IDEM-KEY-1", null, Instant.parse("2026-12-27T00:05:00Z"));
        CollectionTaskEntity taskFail = createTask("TASK-FAIL-1", "20261228-0800", "WECHAT_IMAGE",
                DAY_2, "B2", "5-6", "FETCH_FAILED", "SECRET-IDEM-KEY-2", "JWXT_901", null);
        taskRepository.saveAll(List.of(taskOk, taskFail));

        NoticeEntity pubNotice = createNotice("NTC-PUB-1", "NTC-VER-001", taskOk.getTaskId(),
                "ACADEMIC_EXCEL", DAY_1, "3-4", "PUBLISHED", false,
                2, 0, 1, "{\"added\":1,\"removed\":0,\"seatCountChanged\":1,\"becameZero\":false}",
                "核验通过");
        NoticeEntity zeroNotice = createNotice("NTC-ZERO-1", "NTC-VER-002", taskOk.getTaskId(),
                "ACADEMIC_EXCEL", DAY_1, "7-8", "PUBLISHED", true,
                0, 0, 0, "{\"added\":0,\"removed\":2,\"seatCountChanged\":0,\"becameZero\":true}",
                "内部核验备注-零空表");
        NoticeEntity pendingNotice = createNotice("NTC-PEND-1", null, taskFail.getTaskId(),
                "WECHAT_IMAGE", DAY_2, "5-6", "PENDING_REVIEW", false,
                2, 1, 1, null, "待核验");
        noticeRepository.saveAll(List.of(pubNotice, zeroNotice, pendingNotice));

        NoticeDetailEntity d1 = createDetail("ROW-1", "NTC-PUB-1", 1, "博2-B204", "B2-B204",
                115, 110, true, "VALID", null, null);
        NoticeDetailEntity d2 = createDetail("ROW-2", "NTC-PEND-1", 1, "博2-A305", "B2-A305",
                90, 100, true, "FIXED", null, null);
        NoticeDetailEntity d3 = createDetail("ROW-3", "NTC-PEND-1", 2, "博2-ERR999", null,
                80, null, false, "ERROR", "VENUE_NAME", "无法匹配实体教室");
        detailRepository.saveAll(List.of(d1, d2, d3));
    }

    @Test
    void enforcesAuthAndKeepsOldEndpointsIsolated() throws Exception {
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));

        for (String token : List.of("student-token", "service-b-token", "service-d-token",
                "service-e-token", "collector-token")) {
            mockMvc.perform(get("/api/v1/resource/agent-tools/notices")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40301));
            mockMvc.perform(get("/api/v1/resource/agent-tools/rooms/B2-B204/layout-summary")
                            .header("Authorization", "Bearer " + token))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40301));
        }

        // 旧接口权限保持不变：SERVICE_C 仍禁止访问含 posId 的 IF-A-03 与管理端 IF-A-10a
        mockMvc.perform(get("/api/v1/resource/rooms/B2-B204/layout")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        mockMvc.perform(get("/api/v1/resource/notices")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
    }

    @Test
    void listsNoticesWithFiltersAndDefaultPublished() throws Exception {
        Map<String, Long> before = snapshotCounts();

        mockMvc.perform(get("/api/v1/resource/agent-tools/notices")
                        .header("Authorization", "Bearer service-c-token")
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].noticeId").value("NTC-PUB-1"))
                .andExpect(jsonPath("$.data.items[0].status").value("PUBLISHED"))
                .andExpect(jsonPath("$.data.items[0].noticeVersion").value("NTC-VER-001"))
                .andExpect(jsonPath("$.data.items[0].reason").doesNotExist())
                .andExpect(jsonPath("$.data.items[0].scope.roomIds[0]").value("B2-B204"))
                .andExpect(jsonPath("$.data.items[0].slots[0]").value("S3"))
                .andExpect(jsonPath("$.data.items[0].slots[1]").value("S4"));

        // 0 间空表对 SERVICE_C 仅返回公开说明，不泄露内部 reviewRemark
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices/NTC-ZERO-1")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.isZeroEmptyList").value(true))
                .andExpect(jsonPath("$.data.reason").value("本时段无开放空教室（0间空表）"));

        // SERVICE_C 严禁查询非 PUBLISHED 状态或 ALL
        for (String forbiddenStatus : List.of("ALL", "PENDING_REVIEW", "REJECTED", "ARCHIVED")) {
            mockMvc.perform(get("/api/v1/resource/agent-tools/notices")
                            .header("Authorization", "Bearer service-c-token")
                            .param("status", forbiddenStatus))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40301));
        }

        // RESOURCE_ADMIN 可查 status=ALL + from/to + slot 过滤，并可见内部 reviewRemark
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices")
                        .header("Authorization", "Bearer admin-token")
                        .param("status", "ALL")
                        .param("from", "2026-12-27")
                        .param("to", "2026-12-28")
                        .param("slot", "S5")
                        .param("buildingId", "B2")
                        .param("roomId", "B2-A305")
                        .param("venueCategory", "公用多媒体"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].noticeId").value("NTC-PEND-1"))
                .andExpect(jsonPath("$.data.items[0].reason").value("待核验"));

        // B2-A305 虽然未出现在 NTC-PUB-1 的明细里，但同楼栋同类别仍可命中用于解释“为何未开放”
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices")
                        .header("Authorization", "Bearer service-c-token")
                        .param("date", "2026-12-27")
                        .param("slot", "S3")
                        .param("roomId", "B2-A305"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].noticeId").value("NTC-PUB-1"));

        // 非法参数：from > to 与 slot/periodPair 冲突
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices")
                        .header("Authorization", "Bearer service-c-token")
                        .param("from", "2026-12-29")
                        .param("to", "2026-12-27"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices")
                        .header("Authorization", "Bearer service-c-token")
                        .param("slot", "S3")
                        .param("periodPair", "5-6"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        assertThat(snapshotCounts()).isEqualTo(before);
    }

    @Test
    void returnsStructuredAbnormalSummaryAndLayoutSummaryWithoutPosId() throws Exception {
        Map<String, Long> before = snapshotCounts();

        // SERVICE_C 严禁查看非 PUBLISHED 公告详情（防止泄露内部审核备注与草稿错误行）
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices/NTC-PEND-1")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // RESOURCE_ADMIN 可查看待审公告详情及结构化异常摘要与内部备注
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices/NTC-PEND-1")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reason").value("待核验"))
                .andExpect(jsonPath("$.data.abnormalSummary.hasAbnormal").value(true))
                .andExpect(jsonPath("$.data.abnormalSummary.unresolvedErrorCount").value(1))
                .andExpect(jsonPath("$.data.abnormalSummary.errorTypes[0]").value("VENUE_NAME"))
                .andExpect(jsonPath("$.data.abnormalSummary.errorItems[0].rawVenueName").value("博2-ERR999"))
                .andExpect(jsonPath("$.data.abnormalSummary.capacityDiffItems[0].delta").value(-10))
                .andExpect(jsonPath("$.data.abnormalSummary.capacityDiffItems[0].direction").value("LAYOUT_HIGHER"))
                .andExpect(jsonPath("$.data.abnormalSummary.affectedPeriodPair").value("5-6"))
                .andExpect(jsonPath("$.data.abnormalSummary.validRowCount").value(1));

        // SERVICE_C 可查已发布公告详情，且不泄露 reviewRemark
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices/NTC-PUB-1")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reason").doesNotExist())
                .andExpect(jsonPath("$.data.abnormalSummary.capacityDiffItems[0].delta").value(5))
                .andExpect(jsonPath("$.data.abnormalSummary.capacityDiffItems[0].direction").value("ACADEMIC_HIGHER"))
                .andExpect(jsonPath("$.data.abnormalSummary.diffSummary.added").value(1));

        // RESOURCE_ADMIN 查已发布公告详情可见内部 reviewRemark
        mockMvc.perform(get("/api/v1/resource/agent-tools/notices/NTC-PUB-1")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reason").value("核验通过"));

        mockMvc.perform(get("/api/v1/resource/agent-tools/notices/NO-SUCH")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));

        MvcResult layoutRes = mockMvc.perform(get("/api/v1/resource/agent-tools/rooms/B2-B204/layout-summary")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.roomId").value("B2-B204"))
                .andExpect(jsonPath("$.data.layoutVersion").value(2))
                .andExpect(jsonPath("$.data.grid.rows").value(2))
                .andExpect(jsonPath("$.data.grid.cols").value(5))
                .andExpect(jsonPath("$.data.totalSeats").value(6))
                .andExpect(jsonPath("$.data.aisleCols[0]").value(2))
                .andExpect(jsonPath("$.data.aisleCols[1]").value(4))
                .andExpect(jsonPath("$.data.zones.length()").value(3))
                .andExpect(jsonPath("$.data.zones[0].zoneCode").value("W"))
                .andExpect(jsonPath("$.data.zones[0].zoneName").value("左区"))
                .andExpect(jsonPath("$.data.zones[1].zoneCode").value("M"))
                .andExpect(jsonPath("$.data.zones[1].zoneName").value("中区"))
                .andExpect(jsonPath("$.data.zones[2].zoneCode").value("R"))
                .andExpect(jsonPath("$.data.zones[2].zoneName").value("右区"))
                .andReturn();

        String layoutBody = layoutRes.getResponse().getContentAsString();
        assertThat(layoutBody).doesNotContain("posId");
        assertThat(layoutBody).doesNotContain("SECRET-POS-");

        mockMvc.perform(get("/api/v1/resource/agent-tools/rooms/B2-A305/layout-summary")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401));

        assertThat(snapshotCounts()).isEqualTo(before);
    }

    @Test
    void listsCollectionTasksWithoutSensitiveFields() throws Exception {
        Map<String, Long> before = snapshotCounts();

        MvcResult res = mockMvc.perform(get("/api/v1/resource/agent-tools/collection-tasks")
                        .header("Authorization", "Bearer service-c-token")
                        .param("stage", "FETCH_FAILED"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].taskId").value("TASK-FAIL-1"))
                .andExpect(jsonPath("$.data.items[0].stage").value("FETCH_FAILED"))
                .andExpect(jsonPath("$.data.items[0].targetDate").value("2026-12-28"))
                .andExpect(jsonPath("$.data.items[0].sourceSystem").value("WECHAT_OFFICIAL_ACCOUNT"))
                .andExpect(jsonPath("$.data.items[0].lastErrorCode").value("JWXT_901"))
                .andExpect(jsonPath("$.data.items[0].lastSuccessAt").doesNotExist())
                .andReturn();

        String body = res.getResponse().getContentAsString();
        assertThat(body).doesNotContain("uploadIdempotencyKey");
        assertThat(body).doesNotContain("SECRET-IDEM-KEY");
        assertThat(body).doesNotContain("nextRunAt");

        mockMvc.perform(get("/api/v1/resource/agent-tools/collection-tasks")
                        .header("Authorization", "Bearer admin-token")
                        .param("sourceType", "ACADEMIC_EXCEL"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(1))
                .andExpect(jsonPath("$.data.items[0].taskId").value("TASK-OK-1"))
                .andExpect(jsonPath("$.data.items[0].sourceSystem").value("ACADEMIC_JWXT"))
                .andExpect(jsonPath("$.data.items[0].lastSuccessAt").isNotEmpty());

        assertThat(snapshotCounts()).isEqualTo(before);
    }

    private Map<String, Long> snapshotCounts() {
        return Map.of(
                "notice", noticeRepository.count(),
                "detail", detailRepository.count(),
                "layout", seatLayoutRepository.count(),
                "position", seatPositionRepository.count(),
                "task", taskRepository.count(),
                "audit", auditLogRepository.count(),
                "outbox", outboxEventRepository.count(),
                "idempotency", idempotencyRecordRepository.count()
        );
    }

    private static CollectionTaskEntity createTask(String taskId, String roundId, String sourceType,
                                                   LocalDate date, String buildingId, String periodPair,
                                                   String stage, String idemKey, String errorCode,
                                                   Instant uploadFinishedAt) {
        CollectionTaskEntity t = new CollectionTaskEntity();
        t.setTaskId(taskId);
        t.setRoundId(roundId);
        t.setTriggerMode("SCHEDULED");
        t.setSourceType(sourceType);
        t.setTargetDate(date);
        t.setTermCode("2026-2027-1");
        t.setAcademicWeek(16);
        t.setWeekday(7);
        t.setCampus("南湖校区");
        t.setBuildingId(buildingId);
        t.setVenueCategory("公用多媒体");
        t.setPeriodPair(periodPair);
        t.setStage(stage);
        t.setUploadIdempotencyKey(idemKey);
        t.setLastErrorCode(errorCode);
        t.setScheduledAt(Instant.parse("2026-12-27T00:00:00Z"));
        t.setUploadFinishedAt(uploadFinishedAt);
        t.setUpdatedAt(Instant.parse("2026-12-27T00:10:00Z"));
        return t;
    }

    private static NoticeEntity createNotice(String noticeId, String version, String taskId, String sourceType,
                                             LocalDate date, String periodPair, String status, boolean zeroEmpty,
                                             int totalRows, int errCount, int capDiffCount, String diffJson,
                                             String remark) {
        NoticeEntity n = new NoticeEntity();
        n.setNoticeId(noticeId);
        n.setNoticeVersion(version);
        n.setTaskId(taskId);
        n.setRoundId("R-1");
        n.setSourceType(sourceType);
        n.setCampus("南湖校区");
        n.setBuildingId("B2");
        n.setVenueCategory("公用多媒体");
        n.setTargetDate(date);
        n.setPeriodPair(periodPair);
        n.setStatus(status);
        n.setZeroEmptyList(zeroEmpty);
        n.setTotalRowCount(totalRows);
        n.setUnresolvedErrorCount(errCount);
        n.setCapacityDiffCount(capDiffCount);
        n.setDiffSummaryJson(diffJson);
        n.setReviewRemark(remark);
        n.setCapturedAt(Instant.parse("2026-12-27T00:05:00Z"));
        n.setValidFrom(Instant.parse("2026-12-27T02:10:00Z"));
        n.setValidTo(Instant.parse("2026-12-27T04:00:00Z"));
        n.setReviewDueAt(Instant.parse("2026-12-27T01:00:00Z"));
        n.setReviewedAt("PUBLISHED".equals(status) ? Instant.parse("2026-12-27T00:20:00Z") : null);
        n.setContentSha256("a".repeat(64));
        n.setRuleVersion("RULE-2026-V1.0");
        n.setUpdatedAt(Instant.parse("2026-12-27T00:20:00Z"));
        return n;
    }

    private static NoticeDetailEntity createDetail(String rowId, String noticeId, int rowNo, String rawVenue,
                                                   String matchedRoomId, Integer academicSeats, Integer layoutCap,
                                                   boolean hasDiff, String rowStatus, String errorField,
                                                   String errorReason) {
        NoticeDetailEntity d = new NoticeDetailEntity();
        d.setRowId(rowId);
        d.setNoticeId(noticeId);
        d.setRowNo(rowNo);
        d.setRawVenueName(rawVenue);
        d.setDraftVenueName(rawVenue);
        d.setMatchedRoomId(matchedRoomId);
        d.setAcademicSeatCount(academicSeats);
        d.setLayoutCapacitySnapshot(layoutCap);
        d.setHasCapacityDiff(hasDiff);
        d.setRowStatus(rowStatus);
        d.setErrorField(errorField);
        d.setErrorReason(errorReason);
        return d;
    }
}
