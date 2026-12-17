package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.IdempotencyRecordRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeErrorHandoverRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ResourceAuditLogRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static org.hamcrest.Matchers.greaterThanOrEqualTo;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class GovernanceAndRulesIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private AcademicCalendarRepository calendarRepository;
    @Autowired private NoticeErrorHandoverRepository handoverRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ResourceAuditLogRepository auditLogRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;

    @BeforeEach
    void setUp() {
        handoverRepository.deleteAll();
        noticeRepository.deleteAll();
        calendarRepository.deleteAll();
        openingRuleRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        auditLogRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();

        OpeningRuleEntity baseRule = new OpeningRuleEntity();
        baseRule.setRuleVersion("RULE-2026-V1.0");
        baseRule.setVersionSeq(1);
        baseRule.setCurrent(true);
        baseRule.setSlotMappingJson("{\"timezone\":\"Asia/Shanghai\"}");
        baseRule.setValidityPolicyJson("{\"requireManualVerification\":true}");
        baseRule.setDisablePolicyJson("{\"reEvaluateOnRestore\":true}");
        baseRule.setChangeReason("初始规则基线");
        baseRule.setCreatedBy("SYSTEM_INIT");
        openingRuleRepository.save(baseRule);

        BuildingEntity b = new BuildingEntity();
        b.setBuildingId("B2");
        b.setBuildingName("博学楼2号楼");
        b.setBuildingType("TEACHING");
        b.setCampus("南湖校区");
        buildingRepository.save(b);

        ClassroomEntity r = new ClassroomEntity();
        r.setRoomId("B2-A302");
        r.setBuildingId("B2");
        r.setFloorNo((short) 3);
        r.setRoomNo("A302");
        r.setAcademicVenueName("博2-A302");
        r.setVenueCategory("公用多媒体");
        classroomRepository.save(r);
    }

    @Test
    void testOpeningRulesAndCalendarAndAuditLogs() throws Exception {
        // IF-A-11a: 读取当前规则（SERVICE_C 可读，SERVICE_B 越权 40301）
        mockMvc.perform(get("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleVersion").value("RULE-2026-V1.0"))
                .andExpect(jsonPath("$.data.versionSeq").value(1));

        mockMvc.perform(get("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // IF-A-11b: 非管理员写入返回 40301
        String updateRuleBody = """
                {
                  "baseVersion": "RULE-2026-V1.0",
                  "reviewTimeoutMinutes": 45,
                  "prefetchHourLocal": 21,
                  "slotMapping": {"timezone": "Asia/Shanghai"},
                  "validityPolicy": {"requireManualVerification": true},
                  "disablePolicy": {"reEvaluateOnRestore": true},
                  "changeReason": "考试周缩短核验提醒至45分钟"
                }
                """;
        mockMvc.perform(put("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer service-c-token")
                        .header("Idempotency-Key", "idem-rule-forbid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateRuleBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // IF-A-11b: 管理员发布新规则版本 -> RULE-2026-V1.1
        mockMvc.perform(put("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-rule-v11")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateRuleBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleVersion").value("RULE-2026-V1.1"))
                .andExpect(jsonPath("$.data.versionSeq").value(2));

        // 过时 baseVersion 返回 40901
        mockMvc.perform(put("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-rule-stale")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(updateRuleBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));

        // A-API-21 & A-API-20: 维护并查询校历
        mockMvc.perform(put("/api/v1/resource/calendars/2026-12-16")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-cal-1216")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "termCode": "2026-2027-1",
                                  "academicWeek": 15,
                                  "weekday": 3,
                                  "dayType": "TEACHING_DAY",
                                  "collectionEnabled": true,
                                  "remark": "第15周周三"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.academicWeek").value(15));

        mockMvc.perform(get("/api/v1/resource/calendars")
                        .header("Authorization", "Bearer service-d-token")
                        .param("termCode", "2026-2027-1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items", hasSize(1)));

        // A-API-22: 审计日志追溯 & 校验所有 eventCategory 严格在 MySQL chk_audit_category 枚举内
        mockMvc.perform(get("/api/v1/resource/audit-logs")
                        .header("Authorization", "Bearer admin-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total", greaterThanOrEqualTo(2)));
        java.util.Set<String> validCategories = java.util.Set.of(
                "RESOURCE", "LAYOUT", "COLLECTION", "NOTICE_REVIEW", "RULE", "HEALTH_ALERT", "HANDOVER", "SECURITY");
        org.assertj.core.api.Assertions.assertThat(auditLogRepository.findAll())
                .allSatisfy(a -> org.assertj.core.api.Assertions.assertThat(validCategories).contains(a.getEventCategory()));
    }

    @Test
    void testNoticeHandoverReceiveAndResolveWithR08() throws Exception {
        String handoverBody = """
                {
                  "ticketNo": "TK-20261216-0001",
                  "roomId": "B2-A302",
                  "date": "2026-12-16",
                  "periodPair": "3-4",
                  "origNoticeVersion": "NTC-20261216-000001",
                  "evidenceSummary": "现场核实该室临时被院系借用",
                  "handedOverBy": "gov_admin_lwj",
                  "handedOverAt": "2026-12-16T10:15:00+08:00",
                  "expectedTicketVersion": 1
                }
                """;

        // A-API-23: 非 SERVICE_E 拒绝
        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-forbid")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // A-API-23: 未知字段、超长 ticketNo、非字符串 origNoticeVersion 必须返回 40001（而非 40901/50001）
        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-ho-unknown-field")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody.replace("\"expectedTicketVersion\": 1",
                                "\"expectedTicketVersion\": 1, \"unexpectedExtra\": \"x\"")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-ho-long-ticket")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody.replace("TK-20261216-0001", "T".repeat(65))))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-ho-bad-type")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody.replace("\"NTC-20261216-000001\"", "12345")))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // A-API-23: SERVICE_E 登记移交线索
        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-ho-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketNo").value("TK-20261216-0001"))
                .andExpect(jsonPath("$.data.status").value("RECEIVED"));

        // TC-E-008: 相同 ticketNo 使用新幂等键重复移交沿用原工单
        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-ho-2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketNo").value("TK-20261216-0001"));

        // R08 回归验证：expectedTicketVersion 1 -> 2 接受并持久化后，再重放 expectedTicketVersion=1 必须返回 40901
        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-ho-v2")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody.replace("\"expectedTicketVersion\": 1", "\"expectedTicketVersion\": 2")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ticketNo").value("TK-20261216-0001"));

        org.assertj.core.api.Assertions.assertThat(
                handoverRepository.findByTicketNo("TK-20261216-0001").orElseThrow().getExpectedTicketVersion()
        ).isEqualTo(2L);

        mockMvc.perform(post("/api/v1/resource/notice-handovers")
                        .header("Authorization", "Bearer service-e-token")
                        .header("Idempotency-Key", "idem-ho-v1-stale")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(handoverBody))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));

        // A-API-24: CORRECTED 缺少 correctedNoticeVersion -> 40001
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-bad")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 2,
                                  "status": "CORRECTED",
                                  "correctedNoticeVersion": null,
                                  "conclusion": "未提供新版本号"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // A-API-24: CORRECTED 必须对应真实存在、已 PUBLISHED 且匹配教室/日期/节次的公告版本
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-missing-ver")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 2,
                                  "status": "CORRECTED",
                                  "correctedNoticeVersion": "NTC-20261216-NOT-EXISTS",
                                  "conclusion": "不存在的公告版本"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 存在但范围不匹配（节次 5-6 != 工单 3-4）与未发布（PENDING_REVIEW）均拒绝且工单仍保持 RECEIVED
        saveNoticeFixture("NTC-ID-WRONG-SCOPE", "NTC-20261216-WRONG1", "B2", "公用多媒体",
                LocalDate.of(2026, 12, 16), "5-6", "PUBLISHED");
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-wrong-scope")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 2,
                                  "status": "CORRECTED",
                                  "correctedNoticeVersion": "NTC-20261216-WRONG1",
                                  "conclusion": "范围不匹配的公告版本"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        saveNoticeFixture("NTC-ID-UNPUB", "NTC-20261216-UNPUB1", "B2", "公用多媒体",
                LocalDate.of(2026, 12, 16), "3-4", "PENDING_REVIEW");
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-unpub")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 2,
                                  "status": "CORRECTED",
                                  "correctedNoticeVersion": "NTC-20261216-UNPUB1",
                                  "conclusion": "尚未核验发布的公告版本"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 原公告本身虽为 PUBLISHED 且范围匹配，但与 origNoticeVersion 相同 -> 拒绝并返回 40001
        saveNoticeFixture("NTC-ID-ORIG-1", "NTC-20261216-000001", "B2", "公用多媒体",
                LocalDate.of(2026, 12, 16), "3-4", "PUBLISHED");
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-same-orig")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 2,
                                  "status": "CORRECTED",
                                  "correctedNoticeVersion": "NTC-20261216-000001",
                                  "conclusion": "误填原报错公告版本"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // 大小写不同但指向同一条原公告（MySQL 版本列 utf8mb4_0900_ai_ci 不区分大小写）：
        // 必须按公告记录主键判定为同一记录并拒绝，且工单状态与版本均不变化
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-same-orig-case")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 2,
                                  "status": "CORRECTED",
                                  "correctedNoticeVersion": "ntc-20261216-000001",
                                  "conclusion": "仅改变字母大小写仍指向原报错公告版本"
                                }
                                """))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        org.assertj.core.api.Assertions.assertThat(
                handoverRepository.findByTicketNo("TK-20261216-0001").orElseThrow().getStatus()
        ).isEqualTo("RECEIVED");
        org.assertj.core.api.Assertions.assertThat(
                handoverRepository.findByTicketNo("TK-20261216-0001").orElseThrow().getVersion()
        ).isEqualTo(2L);

        // 写入范围匹配且已 PUBLISHED 的公告版本后，管理员可正常签收处置完成（当前 version=2）；
        // 请求传入大小写不同的版本号时，落盘与响应必须统一为数据库记录的正式版本号
        saveNoticeFixture("NTC-ID-MATCHED-3", "NTC-20261216-000003", "B2", "公用多媒体",
                LocalDate.of(2026, 12, 16), "3-4", "PUBLISHED");
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 2,
                                  "status": "CORRECTED",
                                  "correctedNoticeVersion": "ntc-20261216-000003",
                                  "conclusion": "已通过人工补传更正并发布新版公告"
                                }
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("CORRECTED"))
                .andExpect(jsonPath("$.data.correctedNoticeVersion").value("NTC-20261216-000003"));
        org.assertj.core.api.Assertions.assertThat(
                handoverRepository.findByTicketNo("TK-20261216-0001").orElseThrow().getCorrectedNoticeVersion()
        ).isEqualTo("NTC-20261216-000003");

        // A-API-24: 终态工单禁止再次处置 -> 40901
        mockMvc.perform(post("/api/v1/resource/notice-handovers/TK-20261216-0001/resolve")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ho-resolve-again")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {
                                  "version": 3,
                                  "status": "CLOSED_NO_CHANGE",
                                  "correctedNoticeVersion": null,
                                  "conclusion": "重复处置"
                                }
                                """))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
    }

    private void saveNoticeFixture(String noticeId, String noticeVersion, String buildingId,
                                   String venueCategory, LocalDate date, String periodPair, String status) {
        Instant now = Instant.now();
        NoticeEntity n = new NoticeEntity();
        n.setNoticeId(noticeId);
        n.setNoticeVersion(noticeVersion);
        n.setTaskId("TASK-FIXTURE-" + noticeId);
        n.setRoundId("20261216-1000");
        n.setSourceType("ACADEMIC_EXCEL");
        n.setCampus("南湖校区");
        n.setBuildingId(buildingId);
        n.setVenueCategory(venueCategory);
        n.setTargetDate(date);
        n.setPeriodPair(periodPair);
        n.setStatus(status);
        n.setCapturedAt(now.minus(1, ChronoUnit.HOURS));
        n.setValidFrom(now.minus(2, ChronoUnit.HOURS));
        n.setValidTo(now.plus(8, ChronoUnit.HOURS));
        n.setReviewDueAt(now.plus(1, ChronoUnit.HOURS));
        n.setContentSha256("a".repeat(64));
        n.setRuleVersion("RULE-2026-V1.0");
        noticeRepository.saveAndFlush(n);
    }
}
