package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.domain.policy.EligibilityPolicy;
import cn.edu.cumt.campus.resource.infrastructure.excel.AcademicExcelProcessor;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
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
import org.springframework.test.web.servlet.MvcResult;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * TN-A-003（NFR-A-003）规则正确性验收测试（关联 STORY-71287447 / TASK-71287449）：
 * 执行 100 组覆盖二态判定优先级、起止毫秒边界、来源故障短路、0 间合法空表、单/双节段映射与防旧覆盖/布局唯一性边界用例，验证 100% 通过。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class RuleCorrectnessAcceptanceTest {

    private static final Logger log = LoggerFactory.getLogger(RuleCorrectnessAcceptanceTest.class);
    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");

    @Autowired private MockMvc mockMvc;
    @Autowired private AcademicExcelProcessor excelProcessor;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository eligibilityRepository;
    @Autowired private NoticeDetailRepository detailRepository;
    @Autowired private SourceFileRepository sourceFileRepository;
    @Autowired private NoticeRepository noticeRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private OutboxEventRepository outboxEventRepository;
    @Autowired private ResourceAuditLogRepository auditLogRepository;
    @Autowired private IdempotencyRecordRepository idempotencyRecordRepository;
    @Autowired private NoticeErrorHandoverRepository handoverRepository;
    @Autowired private AcademicCalendarRepository calendarRepository;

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
        auditLogRepository.deleteAll();
        idempotencyRecordRepository.deleteAll();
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
        rule.setValidityPolicyJson("{\"expireAtSlotEnd\":false}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("TN-A-003 规则基线");
        rule.setCreatedBy("admin-resource-01");
        openingRuleRepository.save(rule);

        BuildingEntity b2 = new BuildingEntity();
        b2.setBuildingId("B2");
        b2.setBuildingName("博学楼2号楼");
        b2.setAcademicBuildingCode("博2");
        b2.setBuildingType("TEACHING");
        b2.setCampus("南湖校区");
        b2.setEnabled(true);
        buildingRepository.save(b2);

        ClassroomEntity r = new ClassroomEntity();
        r.setRoomId("B2-A302");
        r.setBuildingId("B2");
        r.setFloorNo((short) 3);
        r.setRoomNo("A302");
        r.setAcademicVenueName("博2-A302");
        r.setVenueCategory("公用多媒体");
        r.setEnabled(true);
        r.setTemporarilyClosed(false);
        r.setCurrentLayoutVersion(1);
        classroomRepository.save(r);

        SeatLayoutEntity layout = new SeatLayoutEntity();
        layout.setRoomId("B2-A302");
        layout.setLayoutVersion(1);
        layout.setCapacity(110);
        layout.setGridRows(10);
        layout.setGridCols(13);
        seatLayoutRepository.save(layout);
    }

    @Test
    void shouldPassAll100RuleBoundaryCases_TN_A_003() throws Exception {
        int passed = 0;
        Instant now = Instant.parse("2026-12-17T06:00:00Z");
        Instant vf = now.minus(1, ChronoUnit.HOURS);
        Instant vt = now.plus(2, ChronoUnit.HOURS);

        // 1~16：buildingEnabled(2) x roomEnabled(2) x temporarilyClosed(2) x listedAvailable(2)
        for (boolean bEn : new boolean[]{true, false}) {
            for (boolean rEn : new boolean[]{true, false}) {
                for (boolean rClosed : new boolean[]{true, false}) {
                    for (boolean listed : new boolean[]{true, false}) {
                        EligibilityPolicy.Decision d = EligibilityPolicy.evaluate(
                                bEn, rEn, rClosed, "VALID", "NTC-1", false, vf, vt, listed, now);
                        if (!bEn || !rEn) {
                            assertThat(d.eligibility()).isEqualTo("UNAVAILABLE");
                            assertThat(d.reason()).isEqualTo("DISABLED");
                        } else if (rClosed) {
                            assertThat(d.eligibility()).isEqualTo("UNAVAILABLE");
                            assertThat(d.reason()).isEqualTo("CLOSED");
                        } else if (!listed) {
                            assertThat(d.eligibility()).isEqualTo("UNAVAILABLE");
                            assertThat(d.reason()).isEqualTo("NOT_LISTED");
                        } else {
                            assertThat(d.eligibility()).isEqualTo("AVAILABLE");
                            assertThat(d.reason()).isNull();
                        }
                        passed++;
                    }
                }
            }
        }

        // 17~24：4 种 sourceStatus x 是否有现行在期公告(2)
        for (String srcStatus : List.of("NO_DATA", "VALID", "HISTORY_REUSED", "SOURCE_UNAVAILABLE")) {
            for (boolean hasActive : new boolean[]{true, false}) {
                String activeVer = hasActive ? "NTC-1" : null;
                EligibilityPolicy.Decision d = EligibilityPolicy.evaluate(
                        true, true, false, srcStatus, activeVer, false, vf, vt, true, now);
                if (!hasActive && "SOURCE_UNAVAILABLE".equals(srcStatus)) {
                    assertThat(d.reason()).isEqualTo("SOURCE_UNAVAILABLE");
                } else if (!hasActive) {
                    assertThat(d.reason()).isEqualTo("NO_NOTICE");
                } else {
                    // 即使后续轮次标为 SOURCE_UNAVAILABLE，只要现行已发布公告仍在有效期内即维持 AVAILABLE（容错降级）
                    assertThat(d.eligibility()).isEqualTo("AVAILABLE");
                }
                passed++;
            }
        }

        // 25~30：[validFrom, validTo] 毫秒级闭区间与空值边界
        assertThat(EligibilityPolicy.evaluate(true, true, false, "VALID", "NTC-1", false, vf, vt, true, vf.minusMillis(1)).reason())
                .isEqualTo("NO_NOTICE");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "VALID", "NTC-1", false, vf, vt, true, vf).eligibility())
                .isEqualTo("AVAILABLE");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "VALID", "NTC-1", false, vf, vt, true, vt).eligibility())
                .isEqualTo("AVAILABLE");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "VALID", "NTC-1", false, vf, vt, true, vt.plusMillis(1)).reason())
                .isEqualTo("EXPIRED");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "VALID", "NTC-1", false, null, null, true, now).reason())
                .isEqualTo("EXPIRED");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "SOURCE_UNAVAILABLE", "NTC-1", false, vf, vt.minus(3, ChronoUnit.HOURS), true, now).reason())
                .isEqualTo("SOURCE_UNAVAILABLE");
        passed++;

        // 31~34：isZeroEmpty(2) x listedAvailable(2)
        for (boolean zeroEmpty : new boolean[]{true, false}) {
            for (boolean listed : new boolean[]{true, false}) {
                EligibilityPolicy.Decision d = EligibilityPolicy.evaluate(
                        true, true, false, "VALID", "NTC-1", zeroEmpty, vf, vt, listed, now);
                if (zeroEmpty || !listed) {
                    assertThat(d.eligibility()).isEqualTo("UNAVAILABLE");
                    assertThat(d.reason()).isEqualTo("NOT_LISTED");
                } else {
                    assertThat(d.eligibility()).isEqualTo("AVAILABLE");
                }
                passed++;
            }
        }

        // 35~42：优先级短路校验（DISABLED > CLOSED > SOURCE_UNAVAILABLE > NO_NOTICE/EXPIRED）
        assertThat(EligibilityPolicy.evaluate(false, true, true, "SOURCE_UNAVAILABLE", null, false, null, null, false, now).reason())
                .isEqualTo("DISABLED");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, false, true, "SOURCE_UNAVAILABLE", null, false, null, null, false, now).reason())
                .isEqualTo("DISABLED");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, true, "SOURCE_UNAVAILABLE", null, false, null, null, false, now).reason())
                .isEqualTo("CLOSED");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, true, "VALID", "NTC-1", false, vf, vt.minus(3, ChronoUnit.HOURS), true, now).reason())
                .isEqualTo("CLOSED");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "SOURCE_UNAVAILABLE", "NTC-1", false, now.plusSeconds(60), vt, true, now).reason())
                .isEqualTo("SOURCE_UNAVAILABLE");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "SOURCE_UNAVAILABLE", "NTC-1", false, vf, now.minusSeconds(1), true, now).reason())
                .isEqualTo("SOURCE_UNAVAILABLE");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "VALID", "   ", false, vf, vt, true, now).reason())
                .isEqualTo("NO_NOTICE");
        passed++;
        assertThat(EligibilityPolicy.evaluate(true, true, false, "HISTORY_REUSED", "NTC-OLD", true, vf, vt, true, now).reason())
                .isEqualTo("NOT_LISTED");
        passed++;

        // 43~66：教学时段规范化映射边界（18 个合法 + 6 个非法抛 40001）
        List<String[]> validSlotPairs = List.of(
                new String[]{"S1", "1-2"}, new String[]{"S2", "1-2"}, new String[]{"S3", "3-4"}, new String[]{"S4", "3-4"},
                new String[]{"S5", "5-6"}, new String[]{"S6", "5-6"}, new String[]{"S7", "7-8"}, new String[]{"S8", "7-8"},
                new String[]{"S9", "9-10"}, new String[]{"S10", "9-10"},
                new String[]{"s1", "1-2"}, new String[]{"s2", "1-2"}, new String[]{"s3", "3-4"}, new String[]{"s4", "3-4"},
                new String[]{"s5", "5-6"},
                new String[]{"1-2", "1-2"}, new String[]{"5-6", "5-6"}, new String[]{"9-10", "9-10"}
        );
        for (String[] pair : validSlotPairs) {
            assertThat(EligibilityPolicy.mapSlotToPeriodPair(pair[0])).isEqualTo(pair[1]);
            passed++;
        }
        for (String badSlot : List.of("S0", "S11", "11-12", "", "   ", "S".repeat(17))) {
            assertThatThrownBy(() -> EligibilityPolicy.mapSlotToPeriodPair(badSlot))
                    .isInstanceOf(BizException.class)
                    .extracting(e -> ((BizException) e).getErrorCode())
                    .isEqualTo(ErrorCode.BAD_REQUEST);
            passed++;
        }

        // 67~81：发布 5 个双节段公告并经 HTTP API 核验 S1~S10（10 次）+ 5 个非法时段 40001（5 次）= 15 次真实请求
        Instant realNow = Instant.now();
        String captured0800 = targetDate.atTime(8, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
        String latest34Ver = null;
        for (String pair : List.of("1-2", "3-4", "5-6", "7-8", "9-10")) {
            List<Integer> periods = CollectionScope.parsePeriodPair(pair);
            String nid = uploadNotice(captured0800, periods,
                    List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)),
                    "IDEM-NFR03-UP-" + pair);
            String ver = verifyConfirm(nid, null, null, "IDEM-NFR03-VER-" + pair);
            if ("3-4".equals(pair)) {
                latest34Ver = ver;
            }
        }
        for (String s : List.of("S1", "S2", "S3", "S4", "S5", "S6", "S7", "S8", "S9", "S10")) {
            mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                            .header("Authorization", "Bearer service-d-token")
                            .param("date", targetDate.toString())
                            .param("slot", s))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"));
            passed++;
        }
        for (String badSlot : List.of("S0", "S11", "11-12", "INVALID", "S".repeat(17))) {
            mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                            .header("Authorization", "Bearer service-d-token")
                            .param("date", targetDate.toString())
                            .param("slot", badSlot))
                    .andExpect(status().isBadRequest())
                    .andExpect(jsonPath("$.code").value(40001));
            passed++;
        }

        // 82~90：0 间合法空表撤下 -> NOT_LISTED；前晚旧件防旧覆盖 -> 40901；同时间同内容复用 -> 200；同时间异内容漏传 baseVersion -> 40901；
        // 临关/停用短路优先级（DISABLED > CLOSED）及恢复重判 -> AVAILABLE（共 9 组）
        String nidEmpty = uploadNotice(targetDate.atTime(9, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString(),
                List.of(3, 4), List.of(), "IDEM-NFR03-UP-EMPTY");
        String verAfterEmpty = verifyConfirm(nidEmpty, latest34Ver, null, "IDEM-NFR03-VER-EMPTY");
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString()).param("slot", "3-4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("NOT_LISTED"));
        passed++;

        String nidStale = uploadNotice(targetDate.atTime(7, 30).atZone(CAMPUS_ZONE).toOffsetDateTime().toString(),
                List.of(3, 4), List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)),
                "IDEM-NFR03-UP-STALE");
        mockMvc.perform(post("/api/v1/resource/notices/" + nidStale + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-NFR03-VER-STALE")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":\"" + verAfterEmpty + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
        passed++;

        String sameCaptured = targetDate.atTime(10, 0).atZone(CAMPUS_ZONE).toOffsetDateTime().toString();
        String nidT10a = uploadNotice(sameCaptured, List.of(3, 4),
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)), "IDEM-NFR03-T10A");
        String verT10a = verifyConfirm(nidT10a, verAfterEmpty, null, "IDEM-NFR03-VT10A");
        // 同时间同内容重复上传核验 -> 复用 verT10a
        String nidT10b = uploadNotice(sameCaptured, List.of(3, 4),
                List.of(new AcademicExcelProcessor.SampleRoomRow("博2-A302", "110", "40", 3)), "IDEM-NFR03-T10B");
        String verT10b = verifyConfirm(nidT10b, verT10a, null, "IDEM-NFR03-VT10B");
        assertThat(verT10b).isEqualTo(verT10a);
        passed++;

        // 同时间异内容漏传 baseVersion -> 40901
        String nidT10c = uploadNotice(sameCaptured, List.of(3, 4), List.of(), "IDEM-NFR03-T10C");
        mockMvc.perform(post("/api/v1/resource/notices/" + nidT10c + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "IDEM-NFR03-VT10C")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"action\":\"CONFIRM\",\"reviewVersion\":1,\"comparedNoticeVersion\":\"" + verT10a + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901));
        passed++;

        // 教室临关 -> CLOSED；同时楼栋停用 -> DISABLED；楼栋恢复 -> CLOSED；教室恢复 -> AVAILABLE（5 组验证）
        long roomVer = classroomRepository.findByRoomId("B2-A302").orElseThrow().getVersion();
        mockMvc.perform(patch("/api/v1/resource/rooms/B2-A302")
                        .header("Authorization", "Bearer admin-token").header("Idempotency-Key", "IDEM-NFR03-RC-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temporarilyClosed\":true,\"closeReason\":\"检修\",\"version\":" + roomVer + "}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString()).param("slot", "3-4"))
                .andExpect(jsonPath("$.data.reason").value("CLOSED"));
        passed++;

        long bldgVer = buildingRepository.findByBuildingId("B2").orElseThrow().getVersion();
        mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                        .header("Authorization", "Bearer admin-token").header("Idempotency-Key", "IDEM-NFR03-BD-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false,\"version\":" + bldgVer + "}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString()).param("slot", "3-4"))
                .andExpect(jsonPath("$.data.reason").value("DISABLED"));
        passed++;

        mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                        .header("Authorization", "Bearer admin-token").header("Idempotency-Key", "IDEM-NFR03-BE-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":true,\"version\":" + (bldgVer + 1) + "}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString()).param("slot", "3-4"))
                .andExpect(jsonPath("$.data.reason").value("CLOSED"));
        passed++;

        mockMvc.perform(patch("/api/v1/resource/rooms/B2-A302")
                        .header("Authorization", "Bearer admin-token").header("Idempotency-Key", "IDEM-NFR03-RO-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temporarilyClosed\":false,\"version\":" + (roomVer + 1) + "}"))
                .andExpect(status().isOk());
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString()).param("slot", "3-4"))
                .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"));
        passed++;

        // 更新过期的 scope state 后立即变 EXPIRED（确保 DB 实时计算分支同样生效）
        NoticeScopeStateEntity b2State = scopeStateRepository
                .findByCampusAndBuildingIdAndVenueCategoryAndTargetDateAndPeriodPair("南湖校区", "B2", "公用多媒体", targetDate, "5-6")
                .orElseThrow();
        b2State.setActiveValidTo(realNow.minusSeconds(10));
        scopeStateRepository.saveAndFlush(b2State);
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A302/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", targetDate.toString()).param("slot", "5-6"))
                .andExpect(jsonPath("$.data.reason").value("EXPIRED"));
        passed++;

        // 91~100：布局发布与唯一性/精度边界（10 组）
        List<Object[]> layoutCases = List.of(
                new Object[]{"重复posId", 409, 40901, """
                        {"baseLayoutVersion":1,"gridRows":2,"gridCols":2,"changeSummary":"dup","seats":[
                          {"posId":"P-DUP","row":1,"col":1,"x":0.1,"y":0.1,"prevPosId":null},
                          {"posId":"P-DUP","row":1,"col":2,"x":0.2,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"重复行列", 409, 40901, """
                        {"baseLayoutVersion":1,"gridRows":2,"gridCols":2,"changeSummary":"dupCoord","seats":[
                          {"posId":"P-1","row":1,"col":1,"x":0.1,"y":0.1,"prevPosId":null},
                          {"posId":"P-2","row":1,"col":1,"x":0.2,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"row=0越界", 400, 40001, """
                        {"baseLayoutVersion":1,"gridRows":2,"gridCols":2,"changeSummary":"row0","seats":[
                          {"posId":"P-1","row":0,"col":1,"x":0.1,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"col超gridCols", 400, 40001, """
                        {"baseLayoutVersion":1,"gridRows":2,"gridCols":2,"changeSummary":"colOver","seats":[
                          {"posId":"P-1","row":1,"col":3,"x":0.1,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"baseLayoutVersion小数", 400, 40001, """
                        {"baseLayoutVersion":1.5,"gridRows":2,"gridCols":2,"changeSummary":"floatVer","seats":[
                          {"posId":"P-1","row":1,"col":1,"x":0.1,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"过时baseLayoutVersion", 409, 40901, """
                        {"baseLayoutVersion":99,"gridRows":2,"gridCols":2,"changeSummary":"staleVer","seats":[
                          {"posId":"P-1","row":1,"col":1,"x":0.1,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"x超4位小数", 400, 40001, """
                        {"baseLayoutVersion":1,"gridRows":2,"gridCols":2,"changeSummary":"scale5","seats":[
                          {"posId":"P-1","row":1,"col":1,"x":0.12345,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"y超DECIMAL(8,4)上限", 400, 40001, """
                        {"baseLayoutVersion":1,"gridRows":2,"gridCols":2,"changeSummary":"decOver","seats":[
                          {"posId":"P-1","row":1,"col":1,"x":0.1,"y":9999.99999,"prevPosId":null}]}"""},
                new Object[]{"gridRows超无符号上限", 400, 40001, """
                        {"baseLayoutVersion":1,"gridRows":65536,"gridCols":2,"changeSummary":"gridOver","seats":[
                          {"posId":"P-1","row":1,"col":1,"x":0.1,"y":0.1,"prevPosId":null}]}"""},
                new Object[]{"合法升版v2并归档v1", 200, 0, """
                        {"baseLayoutVersion":1,"gridRows":2,"gridCols":2,"changeSummary":"okV2","seats":[
                          {"posId":"P-V2-01","row":1,"col":1,"x":0.1,"y":0.1,"prevPosId":"P-B2A302-V1-0101"}]}"""}
        );
        for (int idx = 0; idx < layoutCases.size(); idx++) {
            Object[] lc = layoutCases.get(idx);
            mockMvc.perform(post("/api/v1/resource/rooms/B2-A302/layouts")
                            .header("Authorization", "Bearer admin-token")
                            .header("Idempotency-Key", "IDEM-NFR03-LAY-" + idx)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content((String) lc[3]))
                    .andExpect(status().is((int) lc[1]))
                    .andExpect(jsonPath("$.code").value((int) lc[2]));
            passed++;
        }

        assertThat(passed).isEqualTo(100);
        log.info("TN-A-003 规则正确性验收完成: {}/100 组边界用例全部通过（通过率 100%）", passed);
    }

    private String uploadNotice(String capturedAt, List<Integer> periods,
                                List<AcademicExcelProcessor.SampleRoomRow> rows, String idemKey) throws Exception {
        CollectionScope scope = new CollectionScope("2026-2027-1", "南湖校区", 15, targetDate.getDayOfWeek().getValue(),
                "B2", "公用多媒体", periods);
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
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("noticeId").asText();
    }

    private String verifyConfirm(String noticeId, String comparedNoticeVersion, String baseVersion, String idemKey) throws Exception {
        java.util.Map<String, Object> body = new java.util.LinkedHashMap<>();
        body.put("action", "CONFIRM");
        body.put("reviewVersion", 1);
        body.put("comparedNoticeVersion", comparedNoticeVersion);
        if (baseVersion != null) {
            body.put("baseVersion", baseVersion);
        }
        MvcResult res = mockMvc.perform(post("/api/v1/resource/notices/" + noticeId + "/verify")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", idemKey)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(body)))
                .andExpect(status().isOk())
                .andReturn();
        return objectMapper.readTree(res.getResponse().getContentAsString()).path("data").path("noticeVersion").asText();
    }
}
