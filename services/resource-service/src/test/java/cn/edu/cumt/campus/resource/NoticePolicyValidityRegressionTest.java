package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.application.CollectionScheduler;
import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor.SampleRoomRow;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeDetailEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 复审阻塞项回归测试：规则时段/有效期策略生效、disablePolicy 优先级、prefetchHourLocal、
 * 教务明细动态教室匹配与未知场地阻断、长 Idempotency-Key 人工补传。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class NoticePolicyValidityRegressionTest {

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final String DEFAULT_SLOT_MAPPING = """
            {"timezone":"Asia/Shanghai","doubleSlots":{
              "1-2":{"slots":["S1","S2"],"start":"08:00","end":"09:50"},
              "3-4":{"slots":["S3","S4"],"start":"10:10","end":"12:00"},
              "5-6":{"slots":["S5","S6"],"start":"14:00","end":"15:50"},
              "7-8":{"slots":["S7","S8"],"start":"16:10","end":"18:00"},
              "9-10":{"slots":["S9","S10"],"start":"19:00","end":"20:50"}}}
            """;
    private static final String DEFAULT_DISABLE_POLICY = """
            {"reEvaluateOnRestore":true,"priorityOrder":["BUILDING_DISABLED","ROOM_DISABLED","TEMP_CLOSED",
              "SOURCE_UNAVAILABLE","NO_OR_EXPIRED_NOTICE","NOT_LISTED"]}
            """;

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
    @Autowired private CollectionScheduler collectionScheduler;

    private int ruleUpdateSeq;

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
        ruleUpdateSeq = 0;

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setReviewTimeoutMinutes(60);
        rule.setPrefetchHourLocal(21);
        rule.setSlotMappingJson(DEFAULT_SLOT_MAPPING);
        rule.setValidityPolicyJson("{\"requireManualVerification\":true,\"expireAtSlotEnd\":true}");
        rule.setDisablePolicyJson(DEFAULT_DISABLE_POLICY);
        rule.setChangeReason("回归测试基线");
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
        room.setCurrentLayoutVersion(1);
        classroomRepository.saveAndFlush(room);

        SeatLayoutEntity layout = new SeatLayoutEntity();
        layout.setRoomId("B2-A302");
        layout.setLayoutVersion(1);
        layout.setCapacity(110);
        layout.setGridRows(10);
        layout.setGridCols(13);
        seatLayoutRepository.saveAndFlush(layout);
    }

    @Test
    void shouldComputeNoticeValidityFromRuleSlotStartAndEndByDefault() throws Exception {
        LocalDate date = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        OffsetDateTime midSlotCapturedAt = date.atTime(10, 30).atZone(CAMPUS_ZONE).toOffsetDateTime();
        String noticeId = upload("IDEM-VAL-SLOT", date, midSlotCapturedAt, List.of(3, 4), "B2", "博2",
                List.of(new SampleRoomRow("博2-A302", "110", "40", 3)));

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId).orElseThrow();
        assertThat(notice.getValidFrom()).isEqualTo(date.atTime(10, 10).atZone(CAMPUS_ZONE).toInstant());
        assertThat(notice.getValidTo()).isEqualTo(date.atTime(12, 0).atZone(CAMPUS_ZONE).toInstant());
    }

    @Test
    void shouldAllowImmediateQueryForUpcomingSlotBeforeSlotStartWhileExpiringAtSlotEnd() throws Exception {
        LocalDate tomorrow = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        OffsetDateTime capturedAt = OffsetDateTime.now(CAMPUS_ZONE).minusMinutes(1)
                .withNano(0);
        String noticeId = upload("IDEM-VAL-PREFETCH", tomorrow, capturedAt, List.of(3, 4), "B2", "博2",
                List.of(new SampleRoomRow("博2-A302", "110", "40", 3)));
        confirm(noticeId, "IDEM-VAL-PREFETCH-VER");

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId).orElseThrow();
        assertThat(notice.getValidFrom()).isEqualTo(capturedAt.toInstant());
        assertThat(notice.getValidTo()).isEqualTo(tomorrow.atTime(12, 0).atZone(CAMPUS_ZONE).toInstant());

        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", tomorrow.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodPair").value("3-4"))
                .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value(nullValue()))
                .andExpect(jsonPath("$.data.validTo")
                        .value(tomorrow + "T12:00:00+08:00"));
    }

    @Test
    void shouldClampBackdatedCapturedAtToPreviousDayStart() throws Exception {
        LocalDate target = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        OffsetDateTime backdatedCapturedAt = target.minusDays(5).atTime(12, 0)
                .atZone(CAMPUS_ZONE).toOffsetDateTime();
        String noticeId = upload("IDEM-VAL-BACKDATED", target, backdatedCapturedAt, List.of(3, 4),
                "B2", "博2", List.of(new SampleRoomRow("博2-A302", "110", "40", 3)));

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId).orElseThrow();
        Instant expectedMinValidFrom = target.minusDays(1).atStartOfDay(CAMPUS_ZONE).toInstant();
        assertThat(notice.getValidFrom()).isEqualTo(expectedMinValidFrom);
        assertThat(notice.getValidTo()).isEqualTo(target.atTime(12, 0).atZone(CAMPUS_ZONE).toInstant());
    }

    @Test
    void shouldExpireImmediatelyAfterSlotEndInsteadOfEndOfDay() throws Exception {
        LocalDate yesterday = LocalDate.now(CAMPUS_ZONE).minusDays(1);
        OffsetDateTime midSlotCapturedAt = yesterday.atTime(10, 30).atZone(CAMPUS_ZONE).toOffsetDateTime();
        String noticeId = upload("IDEM-VAL-EXPIRED", yesterday, midSlotCapturedAt, List.of(3, 4), "B2", "博2",
                List.of(new SampleRoomRow("博2-A302", "110", "40", 3)));
        confirm(noticeId, "IDEM-VAL-EXPIRED-VER");

        Instant expectedFrom = yesterday.atTime(10, 10).atZone(CAMPUS_ZONE).toInstant();
        Instant expectedTo = yesterday.atTime(12, 0).atZone(CAMPUS_ZONE).toInstant();
        NoticeScopeStateEntity state = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair(
                        "南湖校区", "B2", "公用多媒体", yesterday, "3-4")
                .orElseThrow();
        assertThat(state.getActiveValidFrom()).isEqualTo(expectedFrom);
        assertThat(state.getActiveValidTo()).isEqualTo(expectedTo);

        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", yesterday.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodPair").value("3-4"))
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("EXPIRED"))
                .andExpect(jsonPath("$.data.validFrom")
                        .value(yesterday + "T10:10:00+08:00"))
                .andExpect(jsonPath("$.data.validTo")
                        .value(yesterday + "T12:00:00+08:00"));
    }

    @Test
    void shouldUseWholeDayValidityWhenExpireAtSlotEndFalse() throws Exception {
        putRule(21, DEFAULT_SLOT_MAPPING,
                "{\"requireManualVerification\":true,\"expireAtSlotEnd\":false}", DEFAULT_DISABLE_POLICY);
        LocalDate date = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        String noticeId = upload("IDEM-VAL-DAY", date, List.of(3, 4), "B2", "博2",
                List.of(new SampleRoomRow("博2-A302", "110", "40", 3)));

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId).orElseThrow();
        assertThat(notice.getValidFrom()).isEqualTo(date.atStartOfDay(CAMPUS_ZONE).toInstant());
        assertThat(notice.getValidTo())
                .isEqualTo(date.plusDays(1).atStartOfDay(CAMPUS_ZONE).minusSeconds(1).toInstant());

        // A/B 时间格式回归：整点/整分有效期也必须输出秒（00:00:00、23:59:59），不得省略为 00:00
        confirm(noticeId, "IDEM-VAL-DAY-VER");
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", date.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.validFrom").value(date + "T00:00:00+08:00"))
                .andExpect(jsonPath("$.data.validTo").value(date + "T23:59:59+08:00"));
    }

    @Test
    void shouldReadCustomSlotStartAndEndFromRuleSlotMapping() throws Exception {
        String customMapping = """
                {"timezone":"Asia/Shanghai","doubleSlots":{
                  "3-4":{"slots":["S3","S4"],"start":"10:05","end":"11:55"}}}
                """;
        putRule(21, customMapping, "{\"expireAtSlotEnd\":true}", DEFAULT_DISABLE_POLICY);
        LocalDate date = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        OffsetDateTime midSlotCapturedAt = date.atTime(10, 30).atZone(CAMPUS_ZONE).toOffsetDateTime();
        String noticeId = upload("IDEM-VAL-CUSTOM", date, midSlotCapturedAt, List.of(3, 4), "B2", "博2",
                List.of(new SampleRoomRow("博2-A302", "110", "40", 3)));

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId).orElseThrow();
        assertThat(notice.getValidFrom()).isEqualTo(date.atTime(10, 5).atZone(CAMPUS_ZONE).toInstant());
        assertThat(notice.getValidTo()).isEqualTo(date.atTime(11, 55).atZone(CAMPUS_ZONE).toInstant());
    }

    @Test
    void shouldApplyDisablePolicyPriorityOrderUpdatedViaRuleApi() throws Exception {
        LocalDate date = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        ClassroomEntity room = classroomRepository.findByRoomId("B2-A302").orElseThrow();
        room.setTemporarilyClosed(true);
        classroomRepository.saveAndFlush(room);

        NoticeScopeStateEntity unavailable = new NoticeScopeStateEntity();
        unavailable.setCampus("南湖校区");
        unavailable.setBuildingId("B2");
        unavailable.setVenueCategory("公用多媒体");
        unavailable.setTargetDate(date);
        unavailable.setPeriodPair("3-4");
        unavailable.setSourceStatus("SOURCE_UNAVAILABLE");
        unavailable.setActiveIsZeroEmpty(false);
        scopeStateRepository.saveAndFlush(unavailable);

        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", date.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reason").value("CLOSED"));

        // 通过 IF-A-11b 修改 disablePolicy.priorityOrder，使 SOURCE_UNAVAILABLE 优先于 TEMP_CLOSED
        String prioritized = """
                {"reEvaluateOnRestore":true,"priorityOrder":["SOURCE_UNAVAILABLE","TEMP_CLOSED"]}
                """;
        putRule(21, DEFAULT_SLOT_MAPPING, "{\"expireAtSlotEnd\":false}", prioritized);

        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", date.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reason").value("SOURCE_UNAVAILABLE"));
    }

    @Test
    void shouldReadPrefetchHourLocalFromActiveRuleAtRuntime() throws Exception {
        assertThat(collectionScheduler.resolvePrefetchHour()).isEqualTo(21);
        assertThat(collectionScheduler.isPrefetchHour(21)).isTrue();
        assertThat(collectionScheduler.isPrefetchHour(22)).isFalse();

        putRule(22, DEFAULT_SLOT_MAPPING, "{\"expireAtSlotEnd\":false}", DEFAULT_DISABLE_POLICY);
        assertThat(collectionScheduler.resolvePrefetchHour()).isEqualTo(22);
        assertThat(collectionScheduler.isPrefetchHour(22)).isTrue();
        assertThat(collectionScheduler.isPrefetchHour(21)).isFalse();
    }

    @Test
    void shouldMatchDynamicBuildingVenueAndBlockUnknownVenueInsteadOfSilentRemoval() throws Exception {
        BuildingEntity b6 = new BuildingEntity();
        b6.setBuildingId("B6");
        b6.setBuildingName("博学楼6号楼");
        b6.setAcademicBuildingCode("博6");
        b6.setBuildingType("TEACHING");
        b6.setCampus("南湖校区");
        b6.setEnabled(true);
        buildingRepository.saveAndFlush(b6);
        ClassroomEntity b6Room = new ClassroomEntity();
        b6Room.setRoomId("B6-A101");
        b6Room.setBuildingId("B6");
        b6Room.setFloorNo((short) 1);
        b6Room.setRoomNo("A101");
        b6Room.setAcademicVenueName("博6-A101");
        b6Room.setVenueCategory("公用多媒体");
        b6Room.setEnabled(true);
        b6Room.setTemporarilyClosed(false);
        classroomRepository.saveAndFlush(b6Room);

        LocalDate date = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        String dynamicNotice = upload("IDEM-DYN-B6", date, List.of(3, 4), "B6", "博6",
                List.of(new SampleRoomRow("博6-A101", "30", "30", 1)));
        List<NoticeDetailEntity> dynamicRows = noticeDetailRepository.findByNoticeIdOrderByRowNoAsc(dynamicNotice);
        assertThat(dynamicRows).hasSize(1);
        assertThat(dynamicRows.get(0).getRowStatus()).isEqualTo("VALID");
        assertThat(dynamicRows.get(0).getMatchedRoomId()).isEqualTo("B6-A101");

        String unknownNotice = upload("IDEM-DYN-UNKNOWN", date, List.of(3, 4), "B2", "博2",
                List.of(new SampleRoomRow("博9-A101", "30", "30", 1)));
        List<NoticeDetailEntity> unknownRows = noticeDetailRepository.findByNoticeIdOrderByRowNoAsc(unknownNotice);
        assertThat(unknownRows).hasSize(1);
        assertThat(unknownRows.get(0).getRowStatus()).isEqualTo("ERROR");
        assertThat(unknownRows.get(0).getErrorField()).isEqualTo("VENUE_NAME");
        assertThat(noticeRepository.findByNoticeId(unknownNotice).orElseThrow().getUnresolvedErrorCount())
                .isEqualTo(1);
        mockMvc.perform(post("/api/v1/resource/notices/" + unknownNotice + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-DYN-UNKNOWN-VER")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        String onlineNotice = upload("IDEM-DYN-ONLINE", date, List.of(3, 4), "B2", "博2",
                List.of(new SampleRoomRow("博5-BC区线上教室", "30", "30", 1)));
        List<NoticeDetailEntity> onlineRows = noticeDetailRepository.findByNoticeIdOrderByRowNoAsc(onlineNotice);
        assertThat(onlineRows).hasSize(1);
        assertThat(onlineRows.get(0).getRowStatus()).isEqualTo("REMOVED");
        assertThat(noticeRepository.findByNoticeId(onlineNotice).orElseThrow().getUnresolvedErrorCount())
                .isZero();
    }

    @Test
    void shouldAcceptLongIdempotencyKeyForManualUploadWithoutOverflowingTaskColumn() throws Exception {
        String longKey = "K".repeat(100);
        LocalDate date = LocalDate.now(CAMPUS_ZONE).plusDays(1);
        List<SampleRoomRow> rows = List.of(new SampleRoomRow("博2-A302", "110", "40", 3));
        String noticeId = upload(longKey, date, List.of(3, 4), "B2", "博2", rows);

        NoticeEntity notice = noticeRepository.findByNoticeId(noticeId).orElseThrow();
        CollectionTaskEntity task = taskRepository.findByTaskId(notice.getTaskId()).orElseThrow();
        assertThat(task.getUploadIdempotencyKey()).isNotBlank().hasSizeLessThanOrEqualTo(64);
        assertThat(task.getUploadIdempotencyKey()).hasSize(64).isNotEqualTo(longKey);

        // 同长键同内容重试应返回同一 noticeId（幂等重放）
        assertThat(upload(longKey, date, List.of(3, 4), "B2", "博2", rows)).isEqualTo(noticeId);
    }

    private String upload(String idemKey, LocalDate date, List<Integer> periods,
                          String buildingId, String buildingCode, List<SampleRoomRow> rows) throws Exception {
        OffsetDateTime defaultCapturedAt = date.atTime(8, 0).atZone(CAMPUS_ZONE).toOffsetDateTime();
        return upload(idemKey, date, defaultCapturedAt, periods, buildingId, buildingCode, rows);
    }

    private String upload(String idemKey, LocalDate date, OffsetDateTime capturedAt, List<Integer> periods,
                          String buildingId, String buildingCode, List<SampleRoomRow> rows) throws Exception {
        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", buildingCode, "公用多媒体", rows);
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15,
                date.getDayOfWeek().getValue(), buildingId, "公用多媒体", periods);
        MvcResult result = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw-" + Math.abs(idemKey.hashCode()) + ".xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", idemKey)
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", date.toString())
                        .param("capturedAt", capturedAt.toString())
                        .param("scope", objectMapper.writeValueAsString(scope)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(result.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();
    }

    private void confirm(String noticeId, String idemKey) throws Exception {
        mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isOk());
    }

    @SuppressWarnings("unchecked")
    private void putRule(int prefetchHour, String slotMappingJson, String validityPolicyJson,
                         String disablePolicyJson) throws Exception {
        OpeningRuleEntity current = openingRuleRepository.findFirstByCurrentTrueOrderByVersionSeqDesc().orElseThrow();
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("baseVersion", current.getRuleVersion());
        body.put("reviewTimeoutMinutes", current.getReviewTimeoutMinutes());
        body.put("prefetchHourLocal", prefetchHour);
        body.put("slotMapping", objectMapper.readValue(slotMappingJson, Map.class));
        body.put("validityPolicy", objectMapper.readValue(validityPolicyJson, Map.class));
        body.put("disablePolicy", objectMapper.readValue(disablePolicyJson, Map.class));
        body.put("changeReason", "复审回归测试更新规则");
        mockMvc.perform(put("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-rule-reg-" + (++ruleUpdateSeq))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }
}
