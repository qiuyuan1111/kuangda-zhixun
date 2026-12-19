package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeErrorHandoverEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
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
import com.fasterxml.jackson.databind.ObjectMapper;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TN-A-005（NFR-A-005）安全性验收测试（关联 STORY-71287455 / TASK-71287457）：
 * 构造 25 组未授权/越权请求（无令牌/伪造令牌/STUDENT/COLLECTOR_SVC/SERVICE_B~E/RESOURCE_ADMIN 越权），
 * 验证 100% 返回 40101 / 40301 拦截，且全库业务表行数、受保护字段与实体版本号零变更。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SecurityAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(SecurityAcceptanceTest.class);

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

    private final LocalDate targetDate = LocalDate.of(2026, 12, 17);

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

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("安全基线");
        rule.setCreatedBy("SYSTEM_INIT");
        openingRuleRepository.saveAndFlush(rule);

        BuildingEntity b2 = new BuildingEntity();
        b2.setBuildingId("B2");
        b2.setBuildingName("博学楼2号楼");
        b2.setAcademicBuildingCode("博2");
        b2.setBuildingType("TEACHING");
        b2.setCampus("南湖校区");
        b2.setEnabled(true);
        buildingRepository.saveAndFlush(b2);

        ClassroomEntity r = new ClassroomEntity();
        r.setRoomId("B2-A302");
        r.setBuildingId("B2");
        r.setFloorNo((short) 3);
        r.setRoomNo("A302");
        r.setAcademicVenueName("博2-A302");
        r.setVenueCategory("公用多媒体");
        r.setCurrentLayoutVersion(1);
        classroomRepository.saveAndFlush(r);

        SeatLayoutEntity layout = new SeatLayoutEntity();
        layout.setRoomId("B2-A302");
        layout.setLayoutVersion(1);
        layout.setCapacity(110);
        layout.setGridRows(10);
        layout.setGridCols(13);
        seatLayoutRepository.saveAndFlush(layout);

        AcademicCalendarEntity cal = new AcademicCalendarEntity();
        cal.setCalendarDate(targetDate);
        cal.setTermCode("2026-2027-1");
        cal.setAcademicWeek(15);
        cal.setWeekday(4);
        cal.setDayType("TEACHING_DAY");
        cal.setCollectionEnabled(true);
        calendarRepository.saveAndFlush(cal);

        Instant now = Instant.now();
        NoticeEntity notice = new NoticeEntity();
        notice.setNoticeId("NTC-SEC-1");
        notice.setTaskId("TASK-SEC-1");
        notice.setRoundId("20261217-0800");
        notice.setSourceType("ACADEMIC_EXCEL");
        notice.setCampus("南湖校区");
        notice.setBuildingId("B2");
        notice.setVenueCategory("公用多媒体");
        notice.setTargetDate(targetDate);
        notice.setPeriodPair("3-4");
        notice.setStatus("PENDING_REVIEW");
        notice.setCapturedAt(now.minus(1, ChronoUnit.HOURS));
        notice.setValidFrom(now.minus(2, ChronoUnit.HOURS));
        notice.setValidTo(now.plus(8, ChronoUnit.HOURS));
        notice.setReviewDueAt(now.plus(1, ChronoUnit.HOURS));
        notice.setContentSha256("c".repeat(64));
        notice.setRuleVersion("RULE-2026-V1.0");
        noticeRepository.saveAndFlush(notice);

        NoticeDetailEntity detail = new NoticeDetailEntity();
        detail.setRowId("ROW-SEC-1");
        detail.setNoticeId("NTC-SEC-1");
        detail.setRowNo(1);
        detail.setRawVenueName("博2-A302");
        detail.setRawSeatCountText("110");
        detail.setDraftVenueName("博2-A302");
        detail.setMatchedRoomId("B2-A302");
        detail.setAcademicSeatCount(110);
        detail.setRowStatus("VALID");
        detailRepository.saveAndFlush(detail);

        NoticeErrorHandoverEntity handover = new NoticeErrorHandoverEntity();
        handover.setHandoverId("HO-SEC-1");
        handover.setTicketNo("TK-SEC-0001");
        handover.setRoomId("B2-A302");
        handover.setTargetDate(targetDate);
        handover.setPeriodPair("3-4");
        handover.setEvidenceSummary("安全测试基线工单");
        handover.setHandedOverBy("gov_admin");
        handover.setHandedOverAt(now);
        handoverRepository.saveAndFlush(handover);

        SeatPositionEntity position = new SeatPositionEntity();
        position.setRoomId("B2-A302");
        position.setLayoutVersion(1);
        position.setPosId("P-B2A302-V1-0101");
        position.setRowNo(1);
        position.setColNo(1);
        position.setCoordX(new BigDecimal("0.0800"));
        position.setCoordY(new BigDecimal("0.1200"));
        position.setCreatedAt(now);
        seatPositionRepository.saveAndFlush(position);

        NoticeScopeStateEntity scopeState = new NoticeScopeStateEntity();
        scopeState.setCampus("南湖校区");
        scopeState.setBuildingId("B2");
        scopeState.setVenueCategory("公用多媒体");
        scopeState.setTargetDate(targetDate);
        scopeState.setPeriodPair("3-4");
        scopeState.setActiveNoticeId("NTC-SEC-1");
        scopeState.setActiveNoticeVersion("NTC-20261217-0001");
        scopeState.setActiveSourceType("ACADEMIC_EXCEL");
        scopeState.setActiveCapturedAt(now.minus(1, ChronoUnit.HOURS));
        scopeState.setActiveValidFrom(now.minus(2, ChronoUnit.HOURS));
        scopeState.setActiveValidTo(now.plus(8, ChronoUnit.HOURS));
        scopeState.setSourceStatus("VALID");
        scopeState.setUpdatedAt(now);
        scopeStateRepository.saveAndFlush(scopeState);

        RoomSlotEligibilityEntity eligibility = new RoomSlotEligibilityEntity();
        eligibility.setRoomId("B2-A302");
        eligibility.setTargetDate(targetDate);
        eligibility.setPeriodPair("3-4");
        eligibility.setListedAvailable(true);
        eligibility.setNoticeId("NTC-SEC-1");
        eligibility.setNoticeVersion("NTC-20261217-0001");
        eligibility.setSourceType("ACADEMIC_EXCEL");
        eligibility.setCapturedAt(now.minus(1, ChronoUnit.HOURS));
        eligibility.setValidFrom(now.minus(2, ChronoUnit.HOURS));
        eligibility.setValidTo(now.plus(8, ChronoUnit.HOURS));
        eligibility.setUpdatedAt(now);
        eligibilityRepository.saveAndFlush(eligibility);
    }

    @Test
    void shouldInterceptAll25UnauthorizedAndPrivilegeEscalationRequestsWithZeroMutation_TN_A_005() throws Exception {
        Map<String, Object> stateBefore = captureProtectedState();

        byte[] sampleXlsx = excelProcessor.buildStandardSampleWorkbook(
                "南湖校区", "博2", "公用多媒体",
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)));
        String scopeJson = objectMapper.writeValueAsString(
                new CollectionScope("2026-2027-1", "南湖校区", 15, 4, "B2", "公用多媒体", List.of(3, 4)));

        int intercepted = 0;

        // 1~2：无认证头 / 伪造 Bearer 令牌 -> 401 / 40101
        for (MockHttpServletRequestBuilder req : List.of(
                get("/api/v1/resource/rooms").param("date", targetDate.toString()).param("slot", "3-4"),
                patch("/api/v1/resource/buildings/B2").header("Authorization", "Bearer forged-invalid-jwt")
                        .header("Idempotency-Key", "idem-sec-401")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"version\":1}")
        )) {
            mockMvc.perform(req)
                    .andExpect(status().isUnauthorized())
                    .andExpect(jsonPath("$.code").value(40101));
            intercepted++;
        }

        // 3~16：STUDENT 角色越权访问模块 A 所有受限资源/管理/布局/规则接口 -> 403 / 40301（共 14 组）
        List<MockHttpServletRequestBuilder> studentForbidden = List.of(
                get("/api/v1/resource/rooms").param("date", targetDate.toString()).param("slot", "3-4"),
                get("/api/v1/resource/rooms/B2-A302/eligibility").param("date", targetDate.toString()).param("slot", "3-4"),
                get("/api/v1/resource/rooms/B2-A302/layout"),
                get("/api/v1/resource/rooms/B2-A302/layouts"),
                post("/api/v1/resource/rooms/B2-A302/layouts").header("Idempotency-Key", "idem-stu-lay")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"),
                post("/api/v1/resource/buildings").header("Idempotency-Key", "idem-stu-bldg")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"),
                patch("/api/v1/resource/buildings/B2").header("Idempotency-Key", "idem-stu-bpat")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"enabled\":false,\"version\":1}"),
                post("/api/v1/resource/rooms").header("Idempotency-Key", "idem-stu-room")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"),
                patch("/api/v1/resource/rooms/B2-A302").header("Idempotency-Key", "idem-stu-rpat")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"temporarilyClosed\":true,\"version\":1}"),
                get("/api/v1/resource/notices"),
                get("/api/v1/resource/notices/NTC-SEC-1/original"),
                post("/api/v1/resource/notices/NTC-SEC-1/verify").header("Idempotency-Key", "idem-stu-ver")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"REJECT\",\"reviewVersion\":1}"),
                put("/api/v1/resource/opening-rules").header("Idempotency-Key", "idem-stu-rule")
                        .contentType(MediaType.APPLICATION_JSON).content("{}"),
                get("/api/v1/resource/audit-logs")
        );
        for (MockHttpServletRequestBuilder req : studentForbidden) {
            mockMvc.perform(req.header("Authorization", "Bearer student-token"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40301));
            intercepted++;
        }

        // 17：STUDENT 尝试上传公告原件 -> 403 / 40301
        mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", sampleXlsx))
                        .header("Authorization", "Bearer student-token")
                        .header("Idempotency-Key", "idem-stu-up")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", "2026-12-17T08:00:00+08:00")
                        .param("scope", scopeJson))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        intercepted++;

        // 18~20：COLLECTOR_SVC 越权执行核验发布、修改明细行、调整楼栋状态 -> 403 / 40301
        for (MockHttpServletRequestBuilder req : List.of(
                post("/api/v1/resource/notices/NTC-SEC-1/verify").header("Idempotency-Key", "idem-col-ver")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"),
                patch("/api/v1/resource/notices/NTC-SEC-1/rows/ROW-SEC-1").header("Idempotency-Key", "idem-col-row")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reviewVersion\":1,\"correctionReason\":\"采集越权修改\"}"),
                patch("/api/v1/resource/buildings/B2").header("Idempotency-Key", "idem-col-bldg")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false,\"version\":1}")
        )) {
            mockMvc.perform(req.header("Authorization", "Bearer collector-token"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value(40301));
            intercepted++;
        }

        // 21~24：跨服务角色越权（SERVICE_C 查含 posId 布局 & includeDisabled=true、SERVICE_B 查开放规则、RESOURCE_ADMIN 越权移交登记、SERVICE_E 越权结单）
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/layout")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        intercepted++;

        mockMvc.perform(get("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer service-c-token")
                        .param("includeDisabled", "true"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        intercepted++;

        mockMvc.perform(get("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        intercepted++;

        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-adm-ho")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ticketNo\":\"TK-FORBID\",\"roomId\":\"B2-A302\",\"date\":\"2026-12-17\","
                                + "\"periodPair\":\"3-4\",\"evidenceSummary\":\"x\",\"handedOverBy\":\"x\","
                                + "\"handedOverAt\":\"2026-12-17T10:00:00+08:00\",\"expectedTicketVersion\":1}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        intercepted++;

        // 额外第 25 组：SERVICE_E 不可越权签收处置工单（仅 RESOURCE_ADMIN 可处置）
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-SEC-0001/resolve")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-svce-resolve")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"version\":1,\"status\":\"CLOSED_NO_CHANGE\",\"correctedNoticeVersion\":null,\"conclusion\":\"x\"}"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
        intercepted++;

        assertThat(intercepted).isEqualTo(25);

        // 全库业务表行数与受保护字段前后快照必须完全一致
        Map<String, Object> stateAfter = captureProtectedState();
        assertThat(stateAfter).isEqualTo(stateBefore);

        // 401/403 拦截不写业务写入审计；若后续实现记录安全审计，仅允许 SECURITY 类别，业务表仍须零变更
        assertThat(auditLogRepository.findAll())
                .allSatisfy(audit -> assertThat(audit.getEventCategory()).isEqualTo("SECURITY"));

        log.info("TN-A-005 安全性验收完成: {}/{} 组未授权/越权请求 100% 拦截，数据与版本号零变更", intercepted, intercepted);
    }

    /**
     * 采集全库业务表行数与受保护字段快照：覆盖 seat_position、notice_scope_state、room_slot_eligibility 等
     * 此前未参与比较的表，确保越权请求不会改写任何业务数据。
     */
    private Map<String, Object> captureProtectedState() {
        Map<String, Object> state = new LinkedHashMap<>();

        state.put("count.building", buildingRepository.count());
        state.put("count.classroom", classroomRepository.count());
        state.put("count.seat_layout", seatLayoutRepository.count());
        state.put("count.seat_position", seatPositionRepository.count());
        state.put("count.opening_rule", openingRuleRepository.count());
        state.put("count.academic_calendar", calendarRepository.count());
        state.put("count.notice", noticeRepository.count());
        state.put("count.notice_detail", detailRepository.count());
        state.put("count.source_file", sourceFileRepository.count());
        state.put("count.notice_scope_state", scopeStateRepository.count());
        state.put("count.room_slot_eligibility", eligibilityRepository.count());
        state.put("count.collection_task", taskRepository.count());
        state.put("count.notice_error_handover", handoverRepository.count());
        state.put("count.outbox_event", outboxEventRepository.count());
        state.put("count.idempotency_record", idempotencyRecordRepository.count());

        BuildingEntity building = buildingRepository.findByBuildingId("B2").orElseThrow();
        state.put("row.building.B2", row(
                "buildingName", building.getBuildingName(),
                "buildingType", building.getBuildingType(),
                "campus", building.getCampus(),
                "enabled", building.isEnabled(),
                "version", building.getVersion()));

        ClassroomEntity room = classroomRepository.findByRoomId("B2-A302").orElseThrow();
        state.put("row.classroom.B2-A302", row(
                "buildingId", room.getBuildingId(),
                "floorNo", room.getFloorNo(),
                "roomNo", room.getRoomNo(),
                "academicVenueName", room.getAcademicVenueName(),
                "venueCategory", room.getVenueCategory(),
                "enabled", room.isEnabled(),
                "temporarilyClosed", room.isTemporarilyClosed(),
                "currentLayoutVersion", room.getCurrentLayoutVersion(),
                "version", room.getVersion()));

        SeatLayoutEntity layout = seatLayoutRepository.findByRoomIdAndLayoutVersion("B2-A302", 1).orElseThrow();
        state.put("row.seat_layout.B2-A302.v1", row(
                "capacity", layout.getCapacity(),
                "gridRows", layout.getGridRows(),
                "gridCols", layout.getGridCols(),
                "status", layout.getStatus(),
                "changeSummary", layout.getChangeSummary()));

        List<Map<String, Object>> seatPositions = seatPositionRepository
                .findByRoomIdAndLayoutVersionOrderByRowNoAscColNoAsc("B2-A302", 1).stream()
                .map(p -> row(
                        "roomId", p.getRoomId(),
                        "layoutVersion", p.getLayoutVersion(),
                        "posId", p.getPosId(),
                        "rowNo", p.getRowNo(),
                        "colNo", p.getColNo(),
                        "coordX", p.getCoordX() == null ? null : p.getCoordX().toPlainString(),
                        "coordY", p.getCoordY() == null ? null : p.getCoordY().toPlainString(),
                        "prevPosId", p.getPrevPosId()))
                .toList();
        state.put("rows.seat_position.B2-A302.v1", seatPositions);

        OpeningRuleEntity rule = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc().orElseThrow();
        state.put("row.opening_rule.current", row(
                "ruleVersion", rule.getRuleVersion(),
                "versionSeq", rule.getVersionSeq(),
                "current", rule.isCurrent(),
                "reviewTimeoutMinutes", rule.getReviewTimeoutMinutes(),
                "slotMappingJson", rule.getSlotMappingJson()));

        AcademicCalendarEntity calendar = calendarRepository.findByCalendarDate(targetDate).orElseThrow();
        state.put("row.academic_calendar." + targetDate, row(
                "termCode", calendar.getTermCode(),
                "academicWeek", calendar.getAcademicWeek(),
                "weekday", calendar.getWeekday(),
                "dayType", calendar.getDayType(),
                "collectionEnabled", calendar.isCollectionEnabled(),
                "remark", calendar.getRemark()));

        NoticeEntity notice = noticeRepository.findByNoticeId("NTC-SEC-1").orElseThrow();
        state.put("row.notice.NTC-SEC-1", row(
                "status", notice.getStatus(),
                "reviewVersion", notice.getReviewVersion(),
                "overdueNotified", notice.isOverdueNotified(),
                "noticeVersion", notice.getNoticeVersion(),
                "comparedNoticeVersion", notice.getComparedNoticeVersion(),
                "reviewedBy", notice.getReviewedBy(),
                "reviewRemark", notice.getReviewRemark(),
                "reviewDueAt", notice.getReviewDueAt()));

        NoticeDetailEntity detail = detailRepository.findByNoticeIdAndRowId("NTC-SEC-1", "ROW-SEC-1").orElseThrow();
        state.put("row.notice_detail.ROW-SEC-1", row(
                "noticeId", detail.getNoticeId(),
                "rowNo", detail.getRowNo(),
                "rawVenueName", detail.getRawVenueName(),
                "rawSeatCountText", detail.getRawSeatCountText(),
                "draftVenueName", detail.getDraftVenueName(),
                "matchedRoomId", detail.getMatchedRoomId(),
                "academicSeatCount", detail.getAcademicSeatCount(),
                "rowStatus", detail.getRowStatus()));

        NoticeScopeStateEntity scopeState = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        "南湖校区", "B2", "公用多媒体", targetDate, "3-4").orElseThrow();
        state.put("row.notice_scope_state.B2." + targetDate + ".3-4", row(
                "sourceStatus", scopeState.getSourceStatus(),
                "version", scopeState.getVersion(),
                "activeNoticeId", scopeState.getActiveNoticeId(),
                "activeNoticeVersion", scopeState.getActiveNoticeVersion(),
                "activeSourceType", scopeState.getActiveSourceType(),
                "activeIsZeroEmpty", scopeState.isActiveIsZeroEmpty()));

        RoomSlotEligibilityEntity eligibility = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", targetDate, "3-4").orElseThrow();
        state.put("row.room_slot_eligibility.B2-A302." + targetDate + ".3-4", row(
                "listedAvailable", eligibility.isListedAvailable(),
                "noticeId", eligibility.getNoticeId(),
                "noticeVersion", eligibility.getNoticeVersion(),
                "sourceType", eligibility.getSourceType()));

        NoticeErrorHandoverEntity handover = handoverRepository.findByTicketNo("TK-SEC-0001").orElseThrow();
        state.put("row.notice_error_handover.TK-SEC-0001", row(
                "status", handover.getStatus(),
                "version", handover.getVersion(),
                "expectedTicketVersion", handover.getExpectedTicketVersion(),
                "receiverId", handover.getReceiverId(),
                "correctedNoticeVersion", handover.getCorrectedNoticeVersion(),
                "resolutionConclusion", handover.getResolutionConclusion()));

        return state;
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> row = new LinkedHashMap<>();
        for (int i = 0; i + 1 < keyValues.length; i += 2) {
            row.put((String) keyValues[i], keyValues[i + 1]);
        }
        return row;
    }
}
