package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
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
import org.springframework.test.web.servlet.MvcResult;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.hamcrest.Matchers.hasItem;
import static org.hamcrest.Matchers.hasSize;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TN-A-006（NFR-A-006）扩展性验收测试（关联 STORY-71287459 / TASK-71287461）：
 * 验证在核心代码零改动的前提下，仅通过配置与管理接口即可动态扩展教学楼/宿舍、教室台账、自定义座位布局、
 * 新教学时段规则（如 S11/S12 -> 11-12）与校历并立即生效。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ExtensibilityAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(ExtensibilityAcceptanceTest.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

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

    private final LocalDate targetDate = LocalDate.now(CAMPUS_ZONE);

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

        OpeningRuleEntity baseRule = new OpeningRuleEntity();
        baseRule.setRuleVersion("RULE-2026-V1.0");
        baseRule.setVersionSeq(1);
        baseRule.setCurrent(true);
        baseRule.setSlotMappingJson("{}");
        baseRule.setValidityPolicyJson("{\"expireAtSlotEnd\":false}");
        baseRule.setDisablePolicyJson("{}");
        baseRule.setChangeReason("扩展性验收基线规则");
        baseRule.setCreatedBy("SYSTEM_INIT");
        openingRuleRepository.saveAndFlush(baseRule);

        BuildingEntity b2 = new BuildingEntity();
        b2.setBuildingId("B2");
        b2.setBuildingName("博学楼2号楼");
        b2.setAcademicBuildingCode("博2");
        b2.setBuildingType("TEACHING");
        b2.setCampus("南湖校区");
        b2.setEnabled(true);
        buildingRepository.saveAndFlush(b2);
    }

    @Test
    void shouldExtendBuildingsRoomsLayoutsAndOpeningRuleWithoutCodeChanges_TN_A_006() throws Exception {
        // 1. 配置新增教学楼 B6（博6）与新宿舍 DORM-NEW，IF-A-12 立即对模块 C 可见
        mockMvc.perform(post("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-b6")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"buildingId":"B6","buildingName":"博学楼6号楼","buildingType":"TEACHING","academicBuildingCode":"博6","campus":"南湖校区"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildingId").value("B6"));

        mockMvc.perform(post("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-dorm")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"buildingId":"DORM-NEW","buildingName":"新兰苑公寓","buildingType":"DORM","campus":"南湖校区"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.buildingType").value("DORM"));

        mockMvc.perform(get("/api/v1/resource/buildings")
                        .header("Authorization", "Bearer service-c-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[*].buildingId", hasItem("B6")))
                .andExpect(jsonPath("$.data.items[*].buildingId", hasItem("DORM-NEW")));

        // 2. 配置新增教室 B6-A101 与 B2-C999 并为 B6-A101 发布自定义 5x6（30 座）布局
        mockMvc.perform(post("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-r-b6")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId":"B6-A101","buildingId":"B6","floor":1,"roomNo":"A101","academicVenueName":"博6-A101","venueCategory":"公用多媒体"}
                                """))
                .andExpect(status().isOk());

        mockMvc.perform(post("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-r-b2c999")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"roomId":"B2-C999","buildingId":"B2","floor":3,"roomNo":"C999","academicVenueName":"博2-C999","venueCategory":"公用多媒体"}
                                """))
                .andExpect(status().isOk());

        List<Map<String, Object>> seats = new ArrayList<>();
        for (int r = 1; r <= 5; r++) {
            for (int c = 1; c <= 6; c++) {
                Map<String, Object> seat = new LinkedHashMap<>();
                seat.put("posId", String.format("P-B6A101-V1-%02d%02d", r, c));
                seat.put("row", r);
                seat.put("col", c);
                seat.put("x", BigDecimal.valueOf(0.10 + (c - 1) * 0.15).setScale(4, RoundingMode.HALF_UP));
                seat.put("y", BigDecimal.valueOf(0.15 + (r - 1) * 0.17).setScale(4, RoundingMode.HALF_UP));
                seat.put("prevPosId", null);
                seats.add(seat);
            }
        }
        Map<String, Object> layoutReq = new LinkedHashMap<>();
        layoutReq.put("baseLayoutVersion", null);
        layoutReq.put("gridRows", 5);
        layoutReq.put("gridCols", 6);
        layoutReq.put("changeSummary", "扩展新教学楼教室 5x6 布局");
        layoutReq.put("seats", seats);

        mockMvc.perform(post("/api/v1/resource/rooms/B6-A101/layouts")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-lay-b6")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(layoutReq)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.capacity").value(30));

        mockMvc.perform(get("/api/v1/resource/rooms/B6-A101/layout")
                        .header("Authorization", "Bearer service-d-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.capacity").value(30))
                .andExpect(jsonPath("$.data.seats", hasSize(30)));

        // 3. 配置扩展开放规则：扩展 S11/S12 -> 11-12（基线规则下 S11 返 40001，配置发布后零改代码立即生效）
        mockMvc.perform(get("/api/v1/resource/rooms/B6-A101/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString())
                        .param("slot", "S11"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        String extendRuleBody = """
                {
                  "baseVersion": "RULE-2026-V1.0",
                  "reviewTimeoutMinutes": 45,
                  "prefetchHourLocal": 21,
                  "slotMapping": {
                    "doubleSlots": {
                      "1-2": {"slots": ["S1", "S2"]},
                      "3-4": {"slots": ["S3", "S4"]},
                      "5-6": {"slots": ["S5", "S6"]},
                      "7-8": {"slots": ["S7", "S8"]},
                      "9-10": {"slots": ["S9", "S10"]},
                      "11-12": {"slots": ["S11", "S12"]}
                    }
                  },
                  "validityPolicy": {"requireManualVerification": true, "expireAtSlotEnd": false},
                  "disablePolicy": {"reEvaluateOnRestore": true},
                  "changeReason": "扩展晚间 11-12 节自习时段"
                }
                """;
        mockMvc.perform(put("/api/v1/resource/opening-rules")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-rule-v11")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(extendRuleBody))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.ruleVersion").value("RULE-2026-V1.1"));

        mockMvc.perform(get("/api/v1/resource/rooms/B6-A101/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString())
                        .param("slot", "S11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodPair").value("11-12"))
                .andExpect(jsonPath("$.data.ruleVersion").value("RULE-2026-V1.1"))
                .andExpect(jsonPath("$.data.reason").value("NO_NOTICE"));

        // 4. 动态配置新增教室 B2-C999 的公告导入核验发布并查询 AVAILABLE，同时维护扩展校历
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15, targetDate.getDayOfWeek().getValue(),
                "B2", "公用多媒体", List.of(3, 4));
        byte[] raw = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博2", "公用多媒体",
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-C999", "60", "30", 3)));
        MvcResult upRes = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", raw))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-up-b2c999")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", targetDate.atTime(8, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString())
                        .param("scope", objectMapper.writeValueAsString(scope)))
                .andExpect(status().isOk())
                .andReturn();
        String noticeId = objectMapper.readTree(upRes.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();

        mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-ver-b2c999")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isOk());

        mockMvc.perform(get("/api/v1/resource/rooms/B2-C999/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString())
                        .param("slot", "S3"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.ruleVersion").value("RULE-2026-V1.1"));

        // 4.1 博6 教务明细按台账动态匹配，并验证 S11/S12 -> 11-12 的采集/上传/核验/查询全链路
        CollectionScope scopeB6 = new CollectionScope("2026-2027-1", "南湖校区", 15,
                targetDate.getDayOfWeek().getValue(), "B6", "公用多媒体", List.of(11, 12));
        byte[] rawB6 = excelProcessor.buildStandardSampleWorkbook("南湖校区", "博6", "公用多媒体",
                List.of(new AcademicExcelProcessor.SampleRoomRow("博6-A101", "30", "30", 1)));
        MvcResult upB6 = mockMvc.perform(multipart("/api/v1/resource/notices")
                        .file(new MockMultipartFile("file", "raw-b6.xlsx",
                                "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet", rawB6))
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-up-b6a101-s11")
                        .param("sourceType", "ACADEMIC_EXCEL")
                        .param("date", targetDate.toString())
                        .param("capturedAt", targetDate.atTime(21, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString())
                        .param("scope", objectMapper.writeValueAsString(scopeB6)))
                .andExpect(status().isOk())
                .andReturn();
        String noticeIdB6 = objectMapper.readTree(upB6.getResponse().getContentAsString())
                .path("data").path("noticeId").asText();
        assertThat(detailRepository.findByNoticeIdOrderByRowNoAsc(noticeIdB6))
                .singleElement()
                .satisfies(row -> {
                    assertThat(row.getRowStatus()).isEqualTo("VALID");
                    assertThat(row.getMatchedRoomId()).isEqualTo("B6-A101");
                });
        mockMvc.perform(post("/api/v1/resource/notices/" + noticeIdB6 + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-ver-b6a101-s11")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":null}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/resource/rooms/B6-A101/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString())
                        .param("slot", "S11"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodPair").value("11-12"))
                .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"));

        mockMvc.perform(put("/api/v1/resource/calendars/" + targetDate)
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-ext-cal")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"termCode":"2026-2027-1","academicWeek":15,"weekday":4,"dayType":"TEACHING_DAY","collectionEnabled":true,"remark":"配置扩展校历"}
                                """))
                .andExpect(status().isOk());

        log.info("TN-A-006 扩展性验收完成: 核心代码 0 改动下成功扩展 B6/DORM-NEW/教室/布局/S11时段规则/校历并全量通过");
    }
}
