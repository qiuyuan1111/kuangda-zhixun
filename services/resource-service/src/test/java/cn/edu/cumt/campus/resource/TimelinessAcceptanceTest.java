package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.AcademicCalendarEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OutboxEventEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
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
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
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
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TN-A-002 / NFR-A-002 数据时效性验收测试：
 * 重复执行 100 次闭环操作（34 次公告核验发布 + 33 次教学楼启停 + 33 次教室临关/恢复），
 * 核验每次提交后模块 A 资格查询（IF-A-02）100% 立即生效且同事务写入 Outbox 事件（room.eligibility.changed）。
 * 注：跨模块 C/D 真实 Kafka 消费与查询端 <= 3 秒同步需在公共联调环境验证，本测试仅计量模块 A 本地实测耗时。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class TimelinessAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(TimelinessAcceptanceTest.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private AcademicExcelProcessor excelProcessor;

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

        targetDate = LocalDate.now(CAMPUS_ZONE);

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.0");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setReviewTimeoutMinutes(60);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{\"expireAtSlotEnd\":false}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("TN-A-002 init");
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
    void shouldReflectImmediatelyWithin100PublishBuildingAndRoomCycles_TN_A_002() throws Exception {
        List<Double> noticeElapsedMs = new ArrayList<>(34);
        List<Double> buildingElapsedMs = new ArrayList<>(33);
        List<Double> roomElapsedMs = new ArrayList<>(33);

        ZonedDateTime baseCaptured = targetDate.atTime(8, 0).atZone(CAMPUS_ZONE);
        String comparedNoticeVersion = null;
        long prevScopeOutboxVersion = 0L;

        // 1. 34 次公告核验发布（交替 0 间合法空表 -> NOT_LISTED 与 含博2-A302 -> AVAILABLE，第 34 次为 AVAILABLE）
        for (int i = 0; i < 34; i++) {
            boolean expectAvailable = (i % 2 == 1);
            List<AcademicExcelProcessor.SampleRoomRow> rows = expectAvailable
                    ? List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3))
                    : List.of();

            String noticeId = uploadSample(
                    baseCaptured.plusSeconds(i).toOffsetDateTime().toString(),
                    rows,
                    "IDEM-NFR02-UP-" + i
            );

            String verifyBody = objectMapper.writeValueAsString(new java.util.LinkedHashMap<>() {{
                put("action", "CONFIRM");
                put("reviewVersion", 1);
                put("comparedNoticeVersion", null);
            }});
            if (comparedNoticeVersion != null) {
                verifyBody = String.format(
                        "{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":\"%s\"}",
                        comparedNoticeVersion
                );
            }

            long beforeOutboxCount = outboxEventRepository.count();
            long t0 = System.nanoTime();

            MvcResult verifyRes = mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "IDEM-NFR02-VER-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(verifyBody))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.status").value("PUBLISHED"))
                    .andReturn();

            JsonNode verifyData = objectMapper.readTree(verifyRes.getResponse().getContentAsString()).path("data");
            comparedNoticeVersion = verifyData.path("noticeVersion").asText();

            mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                            .header("Authorization", "Bearer service-d-token")
                            .param("date", targetDate.toString())
                            .param("slot", "S3"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.eligibility").value(expectAvailable ? "AVAILABLE" : "UNAVAILABLE"))
                    .andExpect(jsonPath("$.data.reason").value(expectAvailable ? nullValue() : org.hamcrest.Matchers.is("NOT_LISTED")))
                    .andExpect(jsonPath("$.data.noticeVersion").value(comparedNoticeVersion));

            double ms = (System.nanoTime() - t0) / 1_000_000.0;
            noticeElapsedMs.add(ms);

            assertThat(outboxEventRepository.count()).isEqualTo(beforeOutboxCount + 1);
            OutboxEventEntity latestOutbox = outboxEventRepository.findAll().stream()
                    .max(java.util.Comparator.comparing(OutboxEventEntity::getId))
                    .orElseThrow();
            assertThat(latestOutbox.getEventType()).isEqualTo("room.eligibility.changed");
            assertThat(latestOutbox.getBusinessVersion()).isGreaterThan(prevScopeOutboxVersion);
            prevScopeOutboxVersion = latestOutbox.getBusinessVersion();
        }

        // 2. 33 次教室临时关闭/恢复（在楼栋 B2 保持启用期间交替切换，奇数次后教室处于临关态）
        long prevRoomOutboxVersion = 0L;
        long roomVersion = classroomRepository.findByRoomId("B2-A302").orElseThrow().getVersion();
        for (int i = 0; i < 33; i++) {
            boolean close = (i % 2 == 0);
            long beforeOutboxCount = outboxEventRepository.count();
            long t0 = System.nanoTime();

            MvcResult res = mockMvc.perform(patch("/api/v1/resource/rooms/B2-A302")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "IDEM-NFR02-ROOM-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(String.format(
                                    "{\"temporarilyClosed\":%s,\"closeReason\":%s,\"version\":%d}",
                                    close, close ? "\"设备检修\"" : "null", roomVersion)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.temporarilyClosed").value(close))
                    .andReturn();
            roomVersion = objectMapper.readTree(res.getResponse().getContentAsString())
                    .path("data").path("version").asLong();

            mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                            .header("Authorization", "Bearer service-d-token")
                            .param("date", targetDate.toString())
                            .param("slot", "S3"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.eligibility").value(close ? "UNAVAILABLE" : "AVAILABLE"))
                    .andExpect(jsonPath("$.data.reason").value(close ? org.hamcrest.Matchers.is("CLOSED") : nullValue()));

            double ms = (System.nanoTime() - t0) / 1_000_000.0;
            roomElapsedMs.add(ms);
            assertThat(outboxEventRepository.count()).isEqualTo(beforeOutboxCount + 1);
            OutboxEventEntity latestOutbox = outboxEventRepository.findAll().stream()
                    .max(java.util.Comparator.comparing(OutboxEventEntity::getId))
                    .orElseThrow();
            assertThat(latestOutbox.getEventType()).isEqualTo("room.eligibility.changed");
            assertThat(latestOutbox.getBusinessKey()).isEqualTo("ROOM:B2-A302");
            assertThat(latestOutbox.getBusinessVersion()).isGreaterThan(prevRoomOutboxVersion);
            prevRoomOutboxVersion = latestOutbox.getBusinessVersion();
        }

        // 3. 33 次教学楼停用/启用（B2 初始 enabled=true，因 DISABLED 优先级高于 CLOSED，停用时返回 DISABLED，启用时恢复反映教室态 CLOSED）
        long prevBuildingOutboxVersion = 0L;
        long bldgVersion = buildingRepository.findByBuildingId("B2").orElseThrow().getVersion();
        for (int i = 0; i < 33; i++) {
            boolean enable = (i % 2 == 1);
            long beforeOutboxCount = outboxEventRepository.count();
            long t0 = System.nanoTime();

            MvcResult res = mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "IDEM-NFR02-BLDG-" + i)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(String.format(
                                    "{\"enabled\":%s,\"version\":%d,\"reason\":\"演练第%d轮\"}",
                                    enable, bldgVersion, i + 1)))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.enabled").value(enable))
                    .andReturn();
            bldgVersion = objectMapper.readTree(res.getResponse().getContentAsString())
                    .path("data").path("version").asLong();

            mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                            .header("Authorization", "Bearer service-d-token")
                            .param("date", targetDate.toString())
                            .param("slot", "S3"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                    .andExpect(jsonPath("$.data.reason").value(enable ? "CLOSED" : "DISABLED"));

            double ms = (System.nanoTime() - t0) / 1_000_000.0;
            buildingElapsedMs.add(ms);
            assertThat(outboxEventRepository.count()).isEqualTo(beforeOutboxCount + 1);
            OutboxEventEntity latestOutbox = outboxEventRepository.findAll().stream()
                    .max(java.util.Comparator.comparing(OutboxEventEntity::getId))
                    .orElseThrow();
            assertThat(latestOutbox.getEventType()).isEqualTo("room.eligibility.changed");
            assertThat(latestOutbox.getBusinessKey()).isEqualTo("BUILDING:B2");
            assertThat(latestOutbox.getBusinessVersion()).isGreaterThan(prevBuildingOutboxVersion);
            prevBuildingOutboxVersion = latestOutbox.getBusinessVersion();
        }

        List<Double> all = new ArrayList<>(100);
        all.addAll(noticeElapsedMs);
        all.addAll(roomElapsedMs);
        all.addAll(buildingElapsedMs);
        assertThat(all).hasSize(100);

        Stats totalStats = computeStats(all);
        Stats noticeStats = computeStats(noticeElapsedMs);
        Stats roomStats = computeStats(roomElapsedMs);
        Stats bldgStats = computeStats(buildingElapsedMs);

        log.info("TN-A-002 100-cycle timeliness summary (Module A commit -> IF-A-02 immediate reflection): "
                        + "total(n={}) min={}ms P50={}ms P95={}ms max={}ms | "
                        + "notice(34) min={}ms P50={}ms P95={}ms max={}ms maxVer={} | "
                        + "room(33) min={}ms P50={}ms P95={}ms max={}ms maxVer={} | "
                        + "building(33) min={}ms P50={}ms P95={}ms max={}ms maxVer={}",
                totalStats.count(), totalStats.minMs(), totalStats.p50Ms(), totalStats.p95Ms(), totalStats.maxMs(),
                noticeStats.minMs(), noticeStats.p50Ms(), noticeStats.p95Ms(), noticeStats.maxMs(), prevScopeOutboxVersion,
                roomStats.minMs(), roomStats.p50Ms(), roomStats.p95Ms(), roomStats.maxMs(), prevRoomOutboxVersion,
                bldgStats.minMs(), bldgStats.p50Ms(), bldgStats.p95Ms(), bldgStats.maxMs(), prevBuildingOutboxVersion);

        assertThat(totalStats.maxMs()).isLessThan(3000.0);
        assertThat(outboxEventRepository.findByEventType("room.eligibility.changed")).hasSize(100);
    }

    private String uploadSample(String capturedAt, List<AcademicExcelProcessor.SampleRoomRow> rows, String idemKey) throws Exception {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15, targetDate.getDayOfWeek().getValue(),
                "B2", "公用多媒体", List.of(3, 4));
        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体", rows);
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
        return objectMapper.readTree(res.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();
    }

    private record Stats(int count, double minMs, double p50Ms, double p95Ms, double maxMs) {
    }

    private static Stats computeStats(List<Double> samples) {
        List<Double> sorted = new ArrayList<>(samples);
        Collections.sort(sorted);
        int n = sorted.size();
        double min = round2(sorted.get(0));
        double p50 = round2(sorted.get((int) Math.ceil(0.50 * n) - 1));
        double p95 = round2(sorted.get((int) Math.ceil(0.95 * n) - 1));
        double max = round2(sorted.get(n - 1));
        return new Stats(n, min, p50, p95, max);
    }

    private static double round2(double v) {
        return Math.round(v * 100.0) / 100.0;
    }
}
