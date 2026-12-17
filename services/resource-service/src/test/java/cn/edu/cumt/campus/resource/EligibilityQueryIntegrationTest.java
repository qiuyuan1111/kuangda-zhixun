package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.NoticeScopeStateEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.RoomSlotEligibilityEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.not;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class EligibilityQueryIntegrationTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository roomSlotEligibilityRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;

    private final LocalDate targetDate = LocalDate.of(2026, 12, 16);

    @BeforeEach
    void setUp() {
        roomSlotEligibilityRepository.deleteAll();
        scopeStateRepository.deleteAll();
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
        rule.setChangeReason("初始化测试规则");
        rule.setCreatedBy("admin-resource-01");
        openingRuleRepository.save(rule);

        BuildingEntity b1 = new BuildingEntity();
        b1.setBuildingId("B1");
        b1.setBuildingName("博学楼1号楼");
        b1.setAcademicBuildingCode("博1");
        b1.setBuildingType("TEACHING");
        b1.setCampus("南湖校区");
        b1.setEnabled(true);
        buildingRepository.save(b1);

        BuildingEntity b2 = new BuildingEntity();
        b2.setBuildingId("B2");
        b2.setBuildingName("博学楼2号楼");
        b2.setAcademicBuildingCode("博2");
        b2.setBuildingType("TEACHING");
        b2.setCampus("南湖校区");
        b2.setEnabled(true);
        buildingRepository.save(b2);

        BuildingEntity b3 = new BuildingEntity();
        b3.setBuildingId("B3");
        b3.setBuildingName("博学楼3号楼");
        b3.setAcademicBuildingCode("博3");
        b3.setBuildingType("TEACHING");
        b3.setCampus("南湖校区");
        b3.setEnabled(false);
        buildingRepository.save(b3);

        saveRoom("B1-A203", "B1", (short) 2, "A203", "博1-A203", true, false);
        saveRoom("B1-A303", "B1", (short) 3, "A303", "博1-A303", true, false);
        saveRoom("B1-A401", "B1", (short) 4, "A401", "博1-A401", true, true);
        saveRoom("B2-A201", "B2", (short) 2, "A201", "博2-A201", true, false);
        saveRoom("B3-A101", "B3", (short) 1, "A101", "博3-A101", true, false);
    }

    private void saveRoom(String roomId, String buildingId, short floor, String roomNo,
                          String academicName, boolean enabled, boolean closed) {
        ClassroomEntity room = new ClassroomEntity();
        room.setRoomId(roomId);
        room.setBuildingId(buildingId);
        room.setFloorNo(floor);
        room.setRoomNo(roomNo);
        room.setAcademicVenueName(academicName);
        room.setVenueCategory("公用多媒体");
        room.setEnabled(enabled);
        room.setTemporarilyClosed(closed);
        classroomRepository.save(room);
    }

    @Test
    void testBinaryEligibilityAndUnavailableScopesAndStrictRoles() throws Exception {
        Instant now = Instant.now();
        Instant validFrom = now.minus(1, ChronoUnit.HOURS);
        Instant validTo = now.plus(2, ChronoUnit.HOURS);

        NoticeScopeStateEntity b1State = new NoticeScopeStateEntity();
        b1State.setCampus("南湖校区");
        b1State.setBuildingId("B1");
        b1State.setVenueCategory("公用多媒体");
        b1State.setTargetDate(targetDate);
        b1State.setPeriodPair("3-4");
        b1State.setActiveNoticeId("NTC-001");
        b1State.setActiveNoticeVersion("NTC-20261216-000001");
        b1State.setActiveSourceType("ACADEMIC_EXCEL");
        b1State.setActiveIsZeroEmpty(false);
        b1State.setActiveCapturedAt(now.minus(30, ChronoUnit.MINUTES));
        b1State.setActiveValidFrom(validFrom);
        b1State.setActiveValidTo(validTo);
        b1State.setSourceStatus("VALID");
        scopeStateRepository.save(b1State);

        RoomSlotEligibilityEntity elig = new RoomSlotEligibilityEntity();
        elig.setRoomId("B1-A203");
        elig.setTargetDate(targetDate);
        elig.setPeriodPair("3-4");
        elig.setListedAvailable(true);
        elig.setNoticeId("NTC-001");
        elig.setNoticeVersion("NTC-20261216-000001");
        elig.setSourceType("ACADEMIC_EXCEL");
        elig.setCapturedAt(now.minus(30, ChronoUnit.MINUTES));
        elig.setValidFrom(validFrom);
        elig.setValidTo(validTo);
        roomSlotEligibilityRepository.save(elig);

        NoticeScopeStateEntity b2State = new NoticeScopeStateEntity();
        b2State.setCampus("南湖校区");
        b2State.setBuildingId("B2");
        b2State.setVenueCategory("公用多媒体");
        b2State.setTargetDate(targetDate);
        b2State.setPeriodPair("3-4");
        b2State.setSourceStatus("SOURCE_UNAVAILABLE");
        scopeStateRepository.save(b2State);

        // TC-A-018: STUDENT 与 COLLECTOR_SVC 均禁止调用 IF-A-01
        mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer student-token")
                        .param("date", "2026-12-16")
                        .param("slot", "S3"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer collector-token")
                        .param("date", "2026-12-16")
                        .param("slot", "S3"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // 契约外时段 11-12 与非法日期格式 -> 40001
        mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", "2026-12-16")
                        .param("slot", "11-12"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", "not-a-date")
                        .param("slot", "S3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        // TC-A-007 & TC-A-017: SERVICE_D 身份查询 IF-A-01
        mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", "2026-12-16")
                        .param("slot", "S3")
                        .param("page", "1")
                        .param("pageSize", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(5))
                .andExpect(jsonPath("$.data.items", hasSize(5)))
                .andExpect(jsonPath("$.data.items[0].eligibility").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.items[0].reason").value(nullValue()))
                .andExpect(jsonPath("$.data.items[1].reason").value("NOT_LISTED"))
                .andExpect(jsonPath("$.data.items[2].reason").value("CLOSED"))
                .andExpect(jsonPath("$.data.items[3].reason").value("SOURCE_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[4].reason").value("DISABLED"))
                .andExpect(jsonPath("$.data.unavailableScopes", hasSize(1)))
                .andExpect(jsonPath("$.data.unavailableScopes[0].reason").value("SOURCE_UNAVAILABLE"))
                .andExpect(content().string(not(containsString("posId"))));

        // TC-A-008: IF-A-02 单间教室校验（小写 s4 规范化为 S4）
        mockMvc.perform(get("/api/v1/resource/rooms/B1-A401/eligibility")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", "2026-12-16")
                        .param("slot", "s4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slot").value("S4"))
                .andExpect(jsonPath("$.data.periodPair").value("3-4"))
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("CLOSED"));

        // room_slot_eligibility 变化（listedAvailable / noticeVersion）必须引起 data.snapshotVersion 显式变化
        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String snapBefore = mapper.readTree(mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", "2026-12-16")
                        .param("slot", "3-4"))
                .andReturn().getResponse().getContentAsString()).path("data").path("snapshotVersion").asText();

        elig.setListedAvailable(false);
        roomSlotEligibilityRepository.saveAndFlush(elig);
        String snapAfterListedChange = mapper.readTree(mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", "2026-12-16")
                        .param("slot", "3-4"))
                .andReturn().getResponse().getContentAsString()).path("data").path("snapshotVersion").asText();
        org.assertj.core.api.Assertions.assertThat(snapAfterListedChange).isNotBlank().isNotEqualTo(snapBefore);

        elig.setNoticeVersion("NTC-20261216-000002");
        roomSlotEligibilityRepository.saveAndFlush(elig);
        String snapAfterNoticeChange = mapper.readTree(mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("date", "2026-12-16")
                        .param("slot", "3-4"))
                .andReturn().getResponse().getContentAsString()).path("data").path("snapshotVersion").asText();
        org.assertj.core.api.Assertions.assertThat(snapAfterNoticeChange).isNotBlank().isNotEqualTo(snapAfterListedChange);
    }

    @Test
    void testNoNoticeFutureValidFromAndExpiredEligibility() throws Exception {
        // 无公告 -> NO_NOTICE
        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/eligibility")
                        .header("Authorization", "Bearer admin-token")
                        .param("date", "2026-12-16")
                        .param("slot", "5-6"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("NO_NOTICE"));

        // 未来生效公告（validFrom > now）-> NO_NOTICE
        NoticeScopeStateEntity futureState = new NoticeScopeStateEntity();
        futureState.setCampus("南湖校区");
        futureState.setBuildingId("B1");
        futureState.setVenueCategory("公用多媒体");
        futureState.setTargetDate(targetDate);
        futureState.setPeriodPair("7-8");
        futureState.setActiveNoticeId("NTC-FUT");
        futureState.setActiveNoticeVersion("NTC-20261216-000088");
        futureState.setActiveSourceType("ACADEMIC_EXCEL");
        futureState.setActiveIsZeroEmpty(false);
        futureState.setActiveCapturedAt(Instant.now());
        futureState.setActiveValidFrom(Instant.now().plus(2, ChronoUnit.HOURS));
        futureState.setActiveValidTo(Instant.now().plus(4, ChronoUnit.HOURS));
        futureState.setSourceStatus("VALID");
        scopeStateRepository.save(futureState);

        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/eligibility")
                        .header("Authorization", "Bearer admin-token")
                        .param("date", "2026-12-16")
                        .param("slot", "7-8"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("NO_NOTICE"));

        // 公告已过期 -> EXPIRED
        NoticeScopeStateEntity expiredState = new NoticeScopeStateEntity();
        expiredState.setCampus("南湖校区");
        expiredState.setBuildingId("B1");
        expiredState.setVenueCategory("公用多媒体");
        expiredState.setTargetDate(targetDate);
        expiredState.setPeriodPair("5-6");
        expiredState.setActiveNoticeId("NTC-OLD");
        expiredState.setActiveNoticeVersion("NTC-20261216-000099");
        expiredState.setActiveSourceType("ACADEMIC_EXCEL");
        expiredState.setActiveIsZeroEmpty(false);
        expiredState.setActiveCapturedAt(Instant.now().minus(5, ChronoUnit.HOURS));
        expiredState.setActiveValidFrom(Instant.now().minus(4, ChronoUnit.HOURS));
        expiredState.setActiveValidTo(Instant.now().minus(1, ChronoUnit.HOURS));
        expiredState.setSourceStatus("VALID");
        scopeStateRepository.save(expiredState);

        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/eligibility")
                        .header("Authorization", "Bearer admin-token")
                        .param("date", "2026-12-16")
                        .param("slot", "S5"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodPair").value("5-6"))
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("EXPIRED"));
    }

    @Test
    void testSnapshotVersionChangesAcrossValidityBoundaryWithoutDbMutation() throws Exception {
        Instant base = Instant.now();
        Instant validFrom = base.minusSeconds(10);
        Instant validTo = base.plusSeconds(2);

        NoticeScopeStateEntity b1State = new NoticeScopeStateEntity();
        b1State.setCampus("南湖校区");
        b1State.setBuildingId("B1");
        b1State.setVenueCategory("公用多媒体");
        b1State.setTargetDate(targetDate);
        b1State.setPeriodPair("9-10");
        b1State.setActiveNoticeId("NTC-WIN-1");
        b1State.setActiveNoticeVersion("NTC-20261216-WIN001");
        b1State.setActiveSourceType("ACADEMIC_EXCEL");
        b1State.setActiveIsZeroEmpty(false);
        b1State.setActiveCapturedAt(base.minusSeconds(30));
        b1State.setActiveValidFrom(validFrom);
        b1State.setActiveValidTo(validTo);
        b1State.setSourceStatus("VALID");
        scopeStateRepository.saveAndFlush(b1State);

        for (String rid : java.util.List.of("B1-A203", "B1-A303")) {
            RoomSlotEligibilityEntity rse = new RoomSlotEligibilityEntity();
            rse.setRoomId(rid);
            rse.setTargetDate(targetDate);
            rse.setPeriodPair("9-10");
            rse.setListedAvailable(true);
            rse.setNoticeId("NTC-WIN-1");
            rse.setNoticeVersion("NTC-20261216-WIN001");
            rse.setSourceType("ACADEMIC_EXCEL");
            rse.setCapturedAt(base.minusSeconds(30));
            rse.setValidFrom(validFrom);
            rse.setValidTo(validTo);
            roomSlotEligibilityRepository.saveAndFlush(rse);
        }

        com.fasterxml.jackson.databind.ObjectMapper mapper = new com.fasterxml.jackson.databind.ObjectMapper();
        String page1Json = mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("buildingId", "B1")
                        .param("date", "2026-12-16")
                        .param("slot", "9-10")
                        .param("page", "1")
                        .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].roomId").value("B1-A203"))
                .andExpect(jsonPath("$.data.items[0].eligibility").value("AVAILABLE"))
                .andReturn().getResponse().getContentAsString();
        String snapPage1 = mapper.readTree(page1Json).path("data").path("snapshotVersion").asText();

        String page2InWindowJson = mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("buildingId", "B1")
                        .param("date", "2026-12-16")
                        .param("slot", "9-10")
                        .param("page", "2")
                        .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].roomId").value("B1-A303"))
                .andExpect(jsonPath("$.data.items[0].eligibility").value("AVAILABLE"))
                .andReturn().getResponse().getContentAsString();
        String snapPage2InWindow = mapper.readTree(page2InWindowJson).path("data").path("snapshotVersion").asText();
        // 同一有效窗口内重复分页查询，snapshotVersion 保持稳定
        org.assertj.core.api.Assertions.assertThat(snapPage2InWindow).isEqualTo(snapPage1);

        // 跨越 validTo 过期边界（不改写任何数据库行），再查第 2 页资格变化且 snapshotVersion 必须变化
        Thread.sleep(2200L);
        String page2AfterExpiryJson = mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-d-token")
                        .param("buildingId", "B1")
                        .param("date", "2026-12-16")
                        .param("slot", "9-10")
                        .param("page", "2")
                        .param("pageSize", "1"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].roomId").value("B1-A303"))
                .andExpect(jsonPath("$.data.items[0].eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[0].reason").value("EXPIRED"))
                .andReturn().getResponse().getContentAsString();
        String snapPage2AfterExpiry = mapper.readTree(page2AfterExpiryJson).path("data").path("snapshotVersion").asText();
        org.assertj.core.api.Assertions.assertThat(snapPage2AfterExpiry).isNotEqualTo(snapPage1);
    }
}
