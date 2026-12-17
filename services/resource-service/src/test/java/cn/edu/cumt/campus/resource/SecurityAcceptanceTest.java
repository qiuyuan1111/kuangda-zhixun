package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeErrorHandoverEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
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

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;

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
 * 构造 24 组未授权/越权请求（无令牌/伪造令牌/STUDENT/COLLECTOR_SVC/SERVICE_B~E/RESOURCE_ADMIN 越权），
 * 验证 100% 返回 40101 / 40301 拦截，且所有业务表数量与实体版本号零变更。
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
    }

    @Test
    void shouldInterceptAll24UnauthorizedAndPrivilegeEscalationRequestsWithZeroMutation_TN_A_005() throws Exception {
        long bldgCount = buildingRepository.count();
        long roomCount = classroomRepository.count();
        long layoutCount = seatLayoutRepository.count();
        long ruleCount = openingRuleRepository.count();
        long calCount = calendarRepository.count();
        long noticeCount = noticeRepository.count();
        long detailCount = detailRepository.count();
        long taskCount = taskRepository.count();
        long handoverCount = handoverRepository.count();
        long outboxCount = outboxEventRepository.count();
        long idemCount = idempotencyRecordRepository.count();
        long bldgVerBefore = buildingRepository.findByBuildingId("B2").orElseThrow().getVersion();
        long roomVerBefore = classroomRepository.findByRoomId("B2-A302").orElseThrow().getVersion();
        int noticeReviewVerBefore = noticeRepository.findByNoticeId("NTC-SEC-1").orElseThrow().getReviewVersion();
        long handoverVerBefore = handoverRepository.findByTicketNo("TK-SEC-0001").orElseThrow().getVersion();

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

        assertThat(intercepted).isGreaterThanOrEqualTo(20);

        // 校验全部业务表数量与关键实体版本号零变更
        assertThat(buildingRepository.count()).isEqualTo(bldgCount);
        assertThat(classroomRepository.count()).isEqualTo(roomCount);
        assertThat(seatLayoutRepository.count()).isEqualTo(layoutCount);
        assertThat(openingRuleRepository.count()).isEqualTo(ruleCount);
        assertThat(calendarRepository.count()).isEqualTo(calCount);
        assertThat(noticeRepository.count()).isEqualTo(noticeCount);
        assertThat(detailRepository.count()).isEqualTo(detailCount);
        assertThat(taskRepository.count()).isEqualTo(taskCount);
        assertThat(handoverRepository.count()).isEqualTo(handoverCount);
        assertThat(outboxEventRepository.count()).isEqualTo(outboxCount);
        assertThat(idempotencyRecordRepository.count()).isEqualTo(idemCount);
        assertThat(buildingRepository.findByBuildingId("B2").orElseThrow().getVersion()).isEqualTo(bldgVerBefore);
        assertThat(classroomRepository.findByRoomId("B2-A302").orElseThrow().getVersion()).isEqualTo(roomVerBefore);
        assertThat(noticeRepository.findByNoticeId("NTC-SEC-1").orElseThrow().getReviewVersion()).isEqualTo(noticeReviewVerBefore);
        assertThat(handoverRepository.findByTicketNo("TK-SEC-0001").orElseThrow().getVersion()).isEqualTo(handoverVerBefore);

        log.info("TN-A-005 安全性验收完成: {}/{} 组未授权/越权请求 100% 拦截，数据与版本号零变更", intercepted, intercepted);
    }
}
