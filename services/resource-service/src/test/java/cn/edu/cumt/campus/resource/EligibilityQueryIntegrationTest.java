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

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private BuildingRepository buildingRepository;

    @Autowired
    private ClassroomRepository classroomRepository;

    @Autowired
    private NoticeScopeStateRepository scopeStateRepository;

    @Autowired
    private RoomSlotEligibilityRepository roomSlotEligibilityRepository;

    @Autowired
    private OpeningRuleRepository openingRuleRepository;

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
    void testBinaryEligibilityAndUnavailableScopesAndAuthBoundary() throws Exception {
        Instant now = Instant.now();
        Instant validFrom = now.minus(1, ChronoUnit.HOURS);
        Instant validTo = now.plus(2, ChronoUnit.HOURS);

        // B1 3-4 节已有生效公告，B1-A203 在列，B1-A303 不在列，B1-A401 临时关闭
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
        b1State.setSourceStatus("OK");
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

        // B2 3-4 节来源最终失败（SOURCE_UNAVAILABLE）
        NoticeScopeStateEntity b2State = new NoticeScopeStateEntity();
        b2State.setCampus("南湖校区");
        b2State.setBuildingId("B2");
        b2State.setVenueCategory("公用多媒体");
        b2State.setTargetDate(targetDate);
        b2State.setPeriodPair("3-4");
        b2State.setSourceStatus("SOURCE_UNAVAILABLE");
        scopeStateRepository.save(b2State);

        // TC-A-018: STUDENT 角色禁止调用 IF-A-01 / IF-A-02
        mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer student-token")
                        .param("date", "2026-12-16")
                        .param("slot", "S3"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));

        // TC-A-007 & TC-A-017: SERVICE 身份查询 IF-A-01（单节 S3 自动映射 3-4，且不泄露 posId）
        mockMvc.perform(get("/api/v1/resource/rooms")
                        .header("Authorization", "Bearer service-token")
                        .param("date", "2026-12-16")
                        .param("slot", "S3")
                        .param("page", "1")
                        .param("pageSize", "20"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.total").value(5))
                .andExpect(jsonPath("$.data.items", hasSize(5)))
                .andExpect(jsonPath("$.data.items[0].roomId").value("B1-A203"))
                .andExpect(jsonPath("$.data.items[0].eligibility").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.items[0].reason").value(nullValue()))
                .andExpect(jsonPath("$.data.items[1].roomId").value("B1-A303"))
                .andExpect(jsonPath("$.data.items[1].eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[1].reason").value("NOT_LISTED"))
                .andExpect(jsonPath("$.data.items[2].roomId").value("B1-A401"))
                .andExpect(jsonPath("$.data.items[2].eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[2].reason").value("CLOSED"))
                .andExpect(jsonPath("$.data.items[3].roomId").value("B2-A201"))
                .andExpect(jsonPath("$.data.items[3].eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[3].reason").value("SOURCE_UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[4].roomId").value("B3-A101"))
                .andExpect(jsonPath("$.data.items[4].eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[4].reason").value("DISABLED"))
                .andExpect(jsonPath("$.data.unavailableScopes", hasSize(1)))
                .andExpect(jsonPath("$.data.unavailableScopes[0].buildingId").value("B2"))
                .andExpect(jsonPath("$.data.unavailableScopes[0].periodPair").value("3-4"))
                .andExpect(jsonPath("$.data.unavailableScopes[0].reason").value("SOURCE_UNAVAILABLE"))
                .andExpect(content().string(not(containsString("posId"))));

        // TC-A-008: IF-A-02 单间教室校验（CLOSED / AVAILABLE）
        mockMvc.perform(get("/api/v1/resource/rooms/B1-A401/eligibility")
                        .header("Authorization", "Bearer service-token")
                        .param("date", "2026-12-16")
                        .param("slot", "S4"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.periodPair").value("3-4"))
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("CLOSED"));
    }

    @Test
    void testNoNoticeAndExpiredEligibility() throws Exception {
        // TC-A-011: 无公告返回 NO_NOTICE
        mockMvc.perform(get("/api/v1/resource/rooms/B1-A203/eligibility")
                        .header("Authorization", "Bearer admin-token")
                        .param("date", "2026-12-16")
                        .param("slot", "5-6"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("NO_NOTICE"));

        // TC-A-011: 公告已过期返回 EXPIRED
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
        expiredState.setSourceStatus("OK");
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
}
