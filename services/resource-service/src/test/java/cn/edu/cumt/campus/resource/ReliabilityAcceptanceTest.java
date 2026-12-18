package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.application.CollectionOrchestrator;
import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.fetcher.MockSampleAcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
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

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TN-A-004 / NFR-A-004 可靠性（容错性与易恢复性）验收测试：
 * 1) 教务查询/导出失败复查 1 次后降级兜底并上报健康告警，零误发布；
 * 2) 上传中断按登记阶段就地续传 + 原件回执丢失按同 Idempotency-Key 重放不重建单；
 * 3) Excel 明细解析失败时 IF-A-07b 严禁确认发布（40001），既有基线公告 100% 完好；
 * 4) /actuator/health 恢复检查耗时远低于 60s 且持久化状态零丢失。
 * 注：独立 OS 进程强杀重启连接真实 MySQL 8.0 实例的恢复实测需在部署环境开展，本类已如实限定范围。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReliabilityAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(ReliabilityAcceptanceTest.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AcademicExcelProcessor excelProcessor;
    @Autowired private MockSampleAcademicFetcher mockFetcher;
    @Autowired private CollectionOrchestrator orchestratorService;

    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private AcademicCalendarRepository calendarRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private NoticeDetailRepository noticeDetailRepository;
    @Autowired private SourceFileRepository sourceFileRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository eligibilityRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private ResourceAuditLogRepository auditLogRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;

    private LocalDate targetDate;

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
        auditLogRepository.deleteAll();
        eligibilityRepository.deleteAll();
        sourceFileRepository.deleteAll();
        noticeDetailRepository.deleteAll();
        scopeStateRepository.deleteAll();
        noticeRepository.deleteAll();
        taskRepository.deleteAll();
        seatPositionRepository.deleteAll();
        seatLayoutRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        calendarRepository.deleteAll();
        openingRuleRepository.deleteAll();

        mockFetcher.setFaultMode(MockSampleAcademicFetcher.FaultMode.NONE);
        mockFetcher.resetCounter();
        orchestratorService.setSimulateUploadFailure(false);

        targetDate = LocalDate.now(CAMPUS_ZONE);

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setReviewTimeoutMinutes(60);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{\"expireAtSlotEnd\":false}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("TN-A-004 init");
        rule.setCreatedBy("admin-resource-01");
        openingRuleRepository.save(rule);

        AcademicCalendarEntity cal = new AcademicCalendarEntity();
        cal.setCalendarDate(targetDate);
        cal.setTermCode("2026-2027-1");
        cal.setAcademicWeek(15);
        cal.setWeekday(targetDate.getDayOfWeek().getValue());
        cal.setCollectionEnabled(true);
        calendarRepository.save(cal);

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
        layout.setCapacity(110);
        layout.setGridRows(9);
        layout.setGridCols(13);
        seatLayoutRepository.save(layout);
    }

    @Test
    void shouldTolerateFailuresResumeIdempotentlyAndPreserveBaseline_TN_A_004() throws Exception {
        // 0. 建立并发布基线有效公告（3-4 节，B2-A302 = AVAILABLE），作为异常期间零误发布、已核验数据零丢失基准
        String baseNoticeId = uploadExcelSample(
                targetDate.atTime(8, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString(),
                List.of(3, 4),
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)),
                "IDEM-NFR04-BASE-UP"
        );
        MvcResult baseVerifyRes = mockMvc.perform(post("/api/v1/resource/notices/" + baseNoticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-NFR04-BASE-VER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PUBLISHED"))
                .andReturn();
        String baseNoticeVersion = objectMapper.readTree(baseVerifyRes.getResponse().getContentAsString())
                .path("data").path("noticeVersion").asText();

        assertBaselineAvailable(baseNoticeVersion);

        // 1. 故障注入一：教务查询/导出失败（5-6 节），复查 1 次后进入 FETCH_FAILED 并上报告警，3-4 基线零影响
        mockFetcher.setFaultMode(MockSampleAcademicFetcher.FaultMode.ALWAYS_TIMEOUT);
        CollectionScope scope56 = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(5, 6));
        String fetchFailStage = orchestratorService.executeSingleTask(
                "TASK-NFR04-FETCH-FAIL", "20261217-0900", "SCHEDULED",
                targetDate, scope56, "博2", OffsetDateTime.now(ZoneOffset.ofHours(8)));

        assertThat(fetchFailStage).isEqualTo("FETCH_FAILED");
        assertThat(mockFetcher.getInvocationCount()).isEqualTo(2);
        CollectionTaskEntity failedTask = taskRepository.findByTaskId("TASK-NFR04-FETCH-FAIL").orElseThrow();
        assertThat(failedTask.getStage()).isEqualTo("FETCH_FAILED");
        assertThat(failedTask.isFallbackHandled()).isTrue();
        assertThat(failedTask.getFallbackStrategy()).isEqualTo("SOURCE_UNAVAILABLE");

        List<OutboxEventEntity> healthAlerts = outboxEventRepository.findByEventType("health.notice");
        assertThat(healthAlerts).isNotEmpty();
        NoticeScopeStateEntity state56 = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        "南湖校区", "B2", "公用多媒体", targetDate, "5-6").orElseThrow();
        assertThat(state56.getSourceStatus()).isEqualTo("SOURCE_UNAVAILABLE");
        assertBaselineAvailable(baseNoticeVersion);

        // 2a. 故障注入二（阶段续传）：取数成功但上传中断 -> UPLOAD_FAILED；恢复后按阶段就地续传，不重查教务
        mockFetcher.setFaultMode(MockSampleAcademicFetcher.FaultMode.NONE);
        mockFetcher.resetCounter();
        orchestratorService.setSimulateUploadFailure(true);

        CollectionScope scope78 = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(7, 8));
        String uploadFailStage = orchestratorService.executeSingleTask(
                "TASK-NFR04-UP-RESUME", "20261217-1000", "SCHEDULED",
                targetDate, scope78, "博2", OffsetDateTime.now(ZoneOffset.ofHours(8)));

        assertThat(uploadFailStage).isEqualTo("UPLOAD_FAILED");
        assertThat(mockFetcher.getInvocationCount()).isEqualTo(1);
        assertThat(scopeStateRepository.findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                "南湖校区", "B2", "公用多媒体", targetDate, "7-8")).isEmpty();

        long noticeCountBeforeResume = noticeRepository.count();
        orchestratorService.setSimulateUploadFailure(false);
        int resumed = orchestratorService.resumePendingUploads();
        assertThat(resumed).isEqualTo(1);
        // 未重新抓取教务，且原阶段续传完成后推进到 PARSED 并仅生成 1 条待审公告（未自动发布）
        assertThat(mockFetcher.getInvocationCount()).isEqualTo(1);
        assertThat(taskRepository.findByTaskId("TASK-NFR04-UP-RESUME").orElseThrow().getStage()).isEqualTo("PARSED");
        assertThat(noticeRepository.count()).isEqualTo(noticeCountBeforeResume + 1);

        // 2b. 故障注入二（回执丢失重传）：对同一原件字节按相同 Idempotency-Key 重复上传，返回同一 noticeId 且无重复建单/归档
        long noticesBeforeReplay = noticeRepository.count();
        long filesBeforeReplay = sourceFileRepository.count();
        byte[] rawReceiptLost = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体",
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)));
        String capturedReceiptLost = targetDate.atTime(10, 5).atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
        String receiptNoticeId1 = uploadExcelBytes(capturedReceiptLost, List.of(3, 4), rawReceiptLost, "IDEM-NFR04-RECEIPT-LOST");
        String receiptNoticeId2 = uploadExcelBytes(capturedReceiptLost, List.of(3, 4), rawReceiptLost, "IDEM-NFR04-RECEIPT-LOST");
        assertThat(receiptNoticeId2).isEqualTo(receiptNoticeId1);
        assertThat(noticeRepository.count()).isEqualTo(noticesBeforeReplay + 1);
        assertThat(sourceFileRepository.count()).isEqualTo(filesBeforeReplay + 1);
        assertBaselineAvailable(baseNoticeVersion);

        // 3. 故障注入三：Excel 明细解析失败（非法座位数 + 未匹配实体教室名）与损坏文件解析失败 -> 严禁发布（40001 阻断），零误发布
        String badParseNoticeId = uploadExcelSample(
                targetDate.atTime(11, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString(),
                List.of(3, 4),
                List.of(
                        new AcademicExcelProcessor.SampleRoomRow("博2-A999", "110", "40", 3),
                        new AcademicExcelProcessor.SampleRoomRow("博2-A302", "NOT_INT", "40", 3)
                ),
                "IDEM-NFR04-PARSE-ERR"
        );
        assertThat(noticeRepository.findByNoticeId(badParseNoticeId).orElseThrow().getUnresolvedErrorCount())
                .isEqualTo(2);

        mockMvc.perform(post("/api/v1/resource/notices/" + badParseNoticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-NFR04-CONFIRM-BAD")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(String.format(
                                "{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":\"%s\"}",
                                baseNoticeVersion)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        assertThat(noticeRepository.findByNoticeId(badParseNoticeId).orElseThrow().getStatus())
                .isEqualTo("PENDING_REVIEW");

        // 损坏 Excel 字节直接拒绝 40001 且不产生任何公告记录
        long noticesBeforeCorrupt = noticeRepository.count();
        CollectionScope corruptScope = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", List.of(3, 4));
        mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "corrupt.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                                "corrupted-excel-bytes".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-NFR04-CORRUPT-XLSX")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", targetDate.atTime(11, 5).atZone(CAMPUS_ZONE).toOffsetDateTime().toString())
                        .param("scope", objectMapper.writeValueAsString(corruptScope)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        assertThat(noticeRepository.count()).isEqualTo(noticesBeforeCorrupt);
        assertBaselineAvailable(baseNoticeVersion);

        // 4. 恢复探针与持久化台账零丢失验证（/actuator/health 响应耗时 << 60s）
        long t0 = System.nanoTime();
        mockMvc.perform(get("/actuator/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        double healthMs = (System.nanoTime() - t0) / 1_000_000.0;
        assertThat(healthMs).isLessThan(60_000.0);

        // 核对基线已发布记录（notice / notice_scope_state / room_slot_eligibility）及故障/续传任务台账 100% 留存
        assertThat(noticeRepository.findByNoticeId(baseNoticeId).orElseThrow().getStatus()).isEqualTo("PUBLISHED");
        NoticeScopeStateEntity state34 = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        "南湖校区", "B2", "公用多媒体", targetDate, "3-4").orElseThrow();
        assertThat(state34.getActiveNoticeVersion()).isEqualTo(baseNoticeVersion);
        RoomSlotEligibilityEntity rse34 = eligibilityRepository
                .findByRoomIdAndTargetDateAndPeriodPair("B2-A302", targetDate, "3-4").orElseThrow();
        assertThat(rse34.isListedAvailable()).isTrue();
        assertThat(rse34.getNoticeVersion()).isEqualTo(baseNoticeVersion);

        log.info("TN-A-004 reliability summary: fetch_fail=FETCH_FAILED(2 retries)+health_notice, "
                        + "upload_resume=PARSED(1 fetch), receipt_idempotent=SAME_NOTICE({}), "
                        + "parse_error_confirm=40001_BLOCKED, health_probe={}ms(<60000ms), baseline_preserved={}",
                receiptNoticeId1, Math.round(healthMs * 100.0) / 100.0, baseNoticeVersion);
    }

    private void assertBaselineAvailable(String expectedNoticeVersion) throws Exception {
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value(nullValue()))
                .andExpect(jsonPath("$.data.noticeVersion").value(expectedNoticeVersion));
    }

    private String uploadExcelSample(String capturedAt, List<Integer> periods,
                                     List<AcademicExcelProcessor.SampleRoomRow> rows,
                                     String idemKey) throws Exception {
        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体", rows);
        return uploadExcelBytes(capturedAt, periods, raw, idemKey);
    }

    private String uploadExcelBytes(String capturedAt, List<Integer> periods,
                                    byte[] raw,
                                    String idemKey) throws Exception {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B2", "公用多媒体", periods);
        MockMultipartFile file = new MockMultipartFile("file", "raw.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw);

        MvcResult res = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(file)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", idemKey)
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", capturedAt)
                        .param("scope", objectMapper.writeValueAsString(scope)))
                .andExpect(status().isOk())
                .andReturn();
        JsonNode root = objectMapper.readTree(res.getResponse().getContentAsString());
        return root.path("data").path("noticeId").asText();
    }
}
