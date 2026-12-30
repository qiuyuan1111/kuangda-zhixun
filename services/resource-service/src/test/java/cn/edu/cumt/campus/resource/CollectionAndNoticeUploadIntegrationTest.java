package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.application.CollectionOrchestrator;
import cn.edu.cumt.campus.resource.application.CollectionScheduler;
import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.config.ResourceProperties;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.fetcher.MockSampleAcademicFetcher;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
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
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SourceFileRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 端到端验收集成测试：覆盖 TC-A-004 / TC-A-016 / TC-A-018 / TC-A-020 / TC-A-024。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CollectionAndNoticeUploadIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AcademicExcelProcessor excelProcessor;
    @Autowired private MockSampleAcademicFetcher mockFetcher;
    @Autowired private CollectionOrchestrator orchestratorService;
    @Autowired private CollectionScheduler collectionScheduler;

    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private AcademicCalendarRepository calendarRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private NoticeDetailRepository noticeDetailRepository;
    @Autowired private SourceFileRepository sourceFileRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;

    private static final LocalDate TEST_DATE = LocalDate.of(2026, 12, 16);

    @BeforeEach
    void setUp() {
        outboxEventRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
        sourceFileRepository.deleteAll();
        noticeDetailRepository.deleteAll();
        scopeStateRepository.deleteAll();
        noticeRepository.deleteAll();
        taskRepository.deleteAll();
        seatLayoutRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        calendarRepository.deleteAll();
        openingRuleRepository.deleteAll();

        mockFetcher.setFaultMode(MockSampleAcademicFetcher.FaultMode.NONE);
        mockFetcher.resetCounter();
        orchestratorService.setSimulateUploadFailure(false);

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setReviewTimeoutMinutes(60);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("init");
        rule.setCreatedBy("admin-xyp");
        openingRuleRepository.save(rule);

        AcademicCalendarEntity cal = new AcademicCalendarEntity();
        cal.setCalendarDate(TEST_DATE);
        cal.setTermCode("2026-2027-1");
        cal.setAcademicWeek(15);
        cal.setWeekday(3);
        cal.setCollectionEnabled(true);
        calendarRepository.save(cal);

        AcademicCalendarEntity nextCal = new AcademicCalendarEntity();
        nextCal.setCalendarDate(TEST_DATE.plusDays(1));
        nextCal.setTermCode("2026-2027-1");
        nextCal.setAcademicWeek(15);
        nextCal.setWeekday(4);
        nextCal.setCollectionEnabled(true);
        calendarRepository.save(nextCal);

        for (int i = 1; i <= 5; i++) {
            BuildingEntity b = new BuildingEntity();
            b.setBuildingId("B" + i);
            b.setBuildingName("博学楼" + i + "号楼");
            b.setAcademicBuildingCode("博" + i);
            b.setBuildingType("TEACHING");
            b.setCampus("南湖校区");
            buildingRepository.save(b);
        }

        // 在博2下建立教室并设置已发布布局容量为 108（与教务 110 座不一致，用于验收 TC-A-020）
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
    void shouldExecuteFull25TaskRoundAndDetectCapacityDiff_TC_A_016_and_020() {
        CollectionOrchestrator.RoundSummary summary =
                orchestratorService.executeRoundForDate(TEST_DATE, "20261216-0800", "SCHEDULED");

        assertThat(summary.totalTasks()).isEqualTo(25);
        assertThat(summary.parsedCount()).isEqualTo(25);
        assertThat(summary.fetchFailedCount()).isZero();
        assertThat(noticeRepository.count()).isEqualTo(25);
        // 每份任务归档原件 + 副本共 2 个 source_file
        assertThat(sourceFileRepository.count()).isEqualTo(50);

        // 核验博2的待审清单中 B2-A302 标出容量差异（110 vs 108），且状态保持 VALID（BR-A-016）
        NoticeDetailEntity detail = noticeDetailRepository.findAll().stream()
                .filter(d -> "B2-A302".equals(d.getMatchedRoomId()))
                .findFirst().orElseThrow();
        assertThat(detail.getAcademicSeatCount()).isEqualTo(110);
        assertThat(detail.getLayoutCapacitySnapshot()).isEqualTo(108);
        assertThat(detail.isHasCapacityDiff()).isTrue();
        assertThat(detail.getRowStatus()).isEqualTo("VALID");
    }

    @Test
    void shouldCollect50TasksAt2100ForTodayAndTomorrow_FR_A_014() {
        List<CollectionOrchestrator.RoundSummary> summaries =
                collectionScheduler.runEveningTodayAndNextDayRoundFor(TEST_DATE);

        assertThat(summaries).hasSize(2);
        assertThat(summaries.get(0).roundId()).isEqualTo("20261216-2100");
        assertThat(summaries.get(0).targetDate()).isEqualTo(TEST_DATE);
        assertThat(summaries.get(0).parsedCount()).isEqualTo(25);

        assertThat(summaries.get(1).roundId()).isEqualTo("20261216-2100-NEXT");
        assertThat(summaries.get(1).targetDate()).isEqualTo(TEST_DATE.plusDays(1));
        assertThat(summaries.get(1).parsedCount()).isEqualTo(25);

        // 21:00 一轮合计生成 50 份待审清单（当天 25 + 次日预取 25）
        assertThat(noticeRepository.count()).isEqualTo(50);
    }

    @Test
    void shouldCollectTodayAndTomorrowOnceAt0800AndSkipHourlyPollingByDefault() {
        OpeningRuleEntity rule = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc().orElseThrow();
        rule.setPrefetchHourLocal(8);
        openingRuleRepository.saveAndFlush(rule);

        // 使用独立局部配置与调度器实例，避免修改 Spring 单例影响并发 @Scheduled 触发
        ResourceProperties isolatedProps = new ResourceProperties();
        isolatedProps.getCollector().setEnabled(true);
        isolatedProps.getCollector().setHourlyPollingEnabled(false);
        isolatedProps.getCollector().setDailyRunHour(null);
        CollectionScheduler isolatedScheduler = new CollectionScheduler(
                isolatedProps, orchestratorService, openingRuleRepository);

        // 配置留空时回落读取开放规则 prefetchHourLocal=8
        assertThat(isolatedScheduler.resolveDailyCollectionHour()).isEqualTo(8);
        assertThat(isolatedScheduler.isDailyCollectionHour(8)).isTrue();
        assertThat(isolatedScheduler.isDailyCollectionHour(9)).isFalse();
        assertThat(isolatedScheduler.isDailyCollectionHour(21)).isFalse();

        // 显式设置 dailyRunHour 时允许覆盖，置回 null 后重新回落规则
        isolatedProps.getCollector().setDailyRunHour(9);
        assertThat(isolatedScheduler.resolveDailyCollectionHour()).isEqualTo(9);
        assertThat(isolatedScheduler.isDailyCollectionHour(9)).isTrue();
        isolatedProps.getCollector().setDailyRunHour(null);
        assertThat(isolatedScheduler.resolveDailyCollectionHour()).isEqualTo(8);

        // 当天多次整点轮询默认关闭：调用 runHourlyTodayRound 不产生任何采集任务或公告
        isolatedScheduler.runHourlyTodayRound();
        assertThat(noticeRepository.count()).isZero();
        assertThat(taskRepository.count()).isZero();

        // 每日 08:00 执行一次：先采当天 25 项，再采后一天（次日）25 项，共 50 份待审清单
        List<CollectionOrchestrator.RoundSummary> summaries =
                isolatedScheduler.runDailyTodayAndNextDayRoundFor(TEST_DATE);
        assertThat(summaries).hasSize(2);
        assertThat(summaries.get(0).roundId()).isEqualTo("20261216-0800");
        assertThat(summaries.get(0).targetDate()).isEqualTo(TEST_DATE);
        assertThat(summaries.get(0).parsedCount()).isEqualTo(25);

        assertThat(summaries.get(1).roundId()).isEqualTo("20261216-0800-NEXT");
        assertThat(summaries.get(1).targetDate()).isEqualTo(TEST_DATE.plusDays(1));
        assertThat(summaries.get(1).parsedCount()).isEqualTo(25);

        assertThat(noticeRepository.count()).isEqualTo(50);
    }

    @Test
    void shouldRetryFetchOnceThenFallbackAndAlert_TC_A_018() {
        mockFetcher.setFaultMode(MockSampleAcademicFetcher.FaultMode.ALWAYS_TIMEOUT);
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 14, 3, "B2", "公用多媒体", List.of(3, 4));

        String stage = orchestratorService.executeSingleTask(
                "TASK-FAIL-B2-34", "20261216-0900", "SCHEDULED",
                TEST_DATE, scope, "博2", OffsetDateTime.now(ZoneOffset.ofHours(8)));

        assertThat(stage).isEqualTo("FETCH_FAILED");
        // 首次 + 原条件复查 1 次 = 2 次调用
        assertThat(mockFetcher.getInvocationCount()).isEqualTo(2);

        CollectionTaskEntity task = taskRepository.findByTaskId("TASK-FAIL-B2-34").orElseThrow();
        assertThat(task.isFallbackHandled()).isTrue();
        assertThat(task.getFallbackStrategy()).isEqualTo("SOURCE_UNAVAILABLE");

        NoticeScopeStateEntity scopeState = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        "南湖校区", "B2", "公用多媒体", TEST_DATE, "3-4").orElseThrow();
        assertThat(scopeState.getSourceStatus()).isEqualTo("SOURCE_UNAVAILABLE");

        // R04 冻结：校验 campus.health.notice.v1 信封与 scope.reason
        List<OutboxEventEntity> alerts = outboxEventRepository.findByEventType("health.notice");
        assertThat(alerts).isNotEmpty();
        assertThat(alerts.get(0).getTopicName()).isEqualTo("campus.health.notice.v1");
        try {
            JsonNode env = objectMapper.readTree(alerts.get(0).getPayloadJson());
            assertThat(env.path("schemaVersion").asInt()).isEqualTo(1);
            assertThat(env.path("sourceModule").asText()).isEqualTo("A");
            assertThat(env.path("payload").path("scope").path("reason").asText()).isEqualTo("SOURCE_UNAVAILABLE");
            assertThat(env.path("payload").path("scopeKey").asText()).isEqualTo(env.path("aggregateKey").asText());
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @Test
    void shouldResumeUploadFromLocalManifestWithoutRefetching_TC_A_024() {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 14, 3, "B2", "公用多媒体", List.of(3, 4));

        // 模拟取数成功但上传中断
        orchestratorService.setSimulateUploadFailure(true);
        String stage1 = orchestratorService.executeSingleTask(
                "TASK-RESUME-B2-34", "20261216-1000", "SCHEDULED",
                TEST_DATE, scope, "博2", OffsetDateTime.now(ZoneOffset.ofHours(8)));

        assertThat(stage1).isEqualTo("UPLOAD_FAILED");
        assertThat(mockFetcher.getInvocationCount()).isEqualTo(1);
        // 仅上传失败绝不标记 SOURCE_UNAVAILABLE（BR-A-020）
        assertThat(scopeStateRepository.findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                "南湖校区", "B2", "公用多媒体", TEST_DATE, "3-4")).isEmpty();

        // 模拟网络恢复 / 服务重启后就地续传
        orchestratorService.setSimulateUploadFailure(false);
        int resumed = orchestratorService.resumePendingUploads();

        assertThat(resumed).isEqualTo(1);
        // 教务查询次数仍为 1 次，证明只重传本地文件未重查教务
        assertThat(mockFetcher.getInvocationCount()).isEqualTo(1);
        assertThat(taskRepository.findByTaskId("TASK-RESUME-B2-34").orElseThrow().getStage()).isEqualTo("PARSED");
        assertThat(noticeRepository.count()).isEqualTo(1);
    }

    @Test
    void shouldEnforceRoleAndIdempotencyOnIfA07Upload_TC_A_004() throws Exception {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 14, 3, "B2", "公用多媒体", List.of(3, 4));
        String scopeJson = objectMapper.writeValueAsString(scope);

        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体",
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)));
        MockMultipartFile file = new MockMultipartFile("file", "raw.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw);

        // 1. 采集任务身份尝试上传 WECHAT_IMAGE -> 40301
        mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(file)
                        .header("Authorization", "Bearer collector-token")
                        .header("Idempotency-Key", "IDEM-WECHAT-DENY")
                        .param("sourceType", "WECHAT_IMAGE")
                        .param("date", TEST_DATE.toString())
                        .param("capturedAt", "2026-12-16T08:00:00+08:00")
                        .param("scope", scopeJson))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // 2. 管理员上传同一 Idempotency-Key 重试 -> 返回同一 noticeId
        MvcResult first = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(file)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-ADMIN-001")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", TEST_DATE.toString())
                        .param("capturedAt", "2026-12-16T08:00:00+08:00")
                        .param("scope", scopeJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andReturn();
        String noticeId1 = objectMapper.readTree(first.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();

        MvcResult retry = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(file)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-ADMIN-001")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", TEST_DATE.toString())
                        .param("capturedAt", "2026-12-16T08:00:00+08:00")
                        .param("scope", scopeJson))
                .andExpect(status().isOk())
                .andReturn();
        String noticeId2 = objectMapper.readTree(retry.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();
        assertThat(noticeId2).isEqualTo(noticeId1);

        // 3. 同一 Idempotency-Key 改传不同内容 -> 40901
        byte[] rawChanged = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体", List.of());
        MockMultipartFile fileChanged = new MockMultipartFile("file", "raw2.xlsx",
                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", rawChanged);
        mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(fileChanged)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-ADMIN-001")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", TEST_DATE.toString())
                        .param("capturedAt", "2026-12-16T08:00:00+08:00")
                        .param("scope", scopeJson))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
    }
}
