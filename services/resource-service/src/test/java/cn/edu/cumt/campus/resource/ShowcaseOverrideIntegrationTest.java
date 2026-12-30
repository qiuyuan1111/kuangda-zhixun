package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatPositionEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ShowcaseOverrideIntegrationTest {

    private static final ZoneId CAMPUS_ZONE = ZoneId.of("Asia/Shanghai");
    private static final Path TEMP_LAYOUTS_FILE = createTempLayoutsFile();

    @DynamicPropertySource
    static void registerShowcaseProperties(DynamicPropertyRegistry registry) {
        registry.add("campus.resource.showcase.enabled", () -> "true");
        registry.add("campus.resource.showcase.layouts-file", () -> TEMP_LAYOUTS_FILE.toString());
        registry.add("campus.resource.showcase.layout-version", () -> "1");
        registry.add("campus.resource.showcase.notice-version-prefix", () -> "SHOWCASE-FIXED");
        registry.add("campus.resource.showcase.published-at", () -> "2026-12-30T12:00:00Z");
        registry.add("campus.resource.showcase.always-open-rooms[0]", () -> "B2-B204");
    }

    @Autowired private MockMvc mockMvc;
    @Autowired private ObjectMapper objectMapper;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository roomSlotEligibilityRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;

    @BeforeEach
    void setUp() {
        seatPositionRepository.deleteAll();
        seatLayoutRepository.deleteAll();
        roomSlotEligibilityRepository.deleteAll();
        scopeStateRepository.deleteAll();
        classroomRepository.deleteAll();
        buildingRepository.deleteAll();
        openingRuleRepository.deleteAll();

        OpeningRuleEntity rule = new OpeningRuleEntity();
        rule.setRuleVersion("RULE-2026-V1.1");
        rule.setVersionSeq(1);
        rule.setCurrent(true);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("测试规则");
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

        ClassroomEntity showcaseRoom = buildRoom("B2-B204", "B2", (short) 2, "B204", "博2-B204", false);
        showcaseRoom.setCurrentLayoutVersion(1);
        classroomRepository.save(showcaseRoom);

        ClassroomEntity normalRoom = buildRoom("B2-A102", "B2", (short) 1, "A102", "博2-A102", false);
        normalRoom.setCurrentLayoutVersion(1);
        classroomRepository.save(normalRoom);

        saveDbLayout("B2-B204", 1, "P-OLD-01", new BigDecimal("0.9900"), new BigDecimal("0.9900"));
        saveDbLayout("B2-A102", 1, "P-NORM-01", new BigDecimal("0.1000"), new BigDecimal("0.2000"));
    }

    @Test
    void shouldReturnShowcaseLayoutWithoutModifyingDatabaseHistory() throws Exception {
        mockMvc.perform(get("/api/v1/resource/rooms/B2-B204/layout")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.roomId").value("B2-B204"))
                .andExpect(jsonPath("$.data.layoutVersion").value(1))
                .andExpect(jsonPath("$.data.capacity").value(2))
                .andExpect(jsonPath("$.data.gridRows").value(9))
                .andExpect(jsonPath("$.data.gridCols").value(16))
                .andExpect(jsonPath("$.data.seats", hasSize(2)))
                .andExpect(jsonPath("$.data.seats[0].posId").value("P-B2B204-V1-0801"))
                .andExpect(jsonPath("$.data.seats[0].row").value(8))
                .andExpect(jsonPath("$.data.seats[0].col").value(1))
                .andExpect(jsonPath("$.data.seats[0].x").value(0.05))
                .andExpect(jsonPath("$.data.seats[0].y").value(0.8));

        // DB 原有记录保持原样
        assertThat(seatPositionRepository.findByRoomIdAndLayoutVersionOrderByRowNoAscColNoAsc("B2-B204", 1))
                .extracting(SeatPositionEntity::getPosId)
                .containsExactly("P-OLD-01");

        // 非展示教室继续走数据库布局
        mockMvc.perform(get("/api/v1/resource/rooms/B2-A102/layout")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.seats", hasSize(1)))
                .andExpect(jsonPath("$.data.seats[0].posId").value("P-NORM-01"));
    }

    @Test
    void shouldKeepShowcaseRoomAvailableAcrossDaysAndPreserveNormalRoomRules() throws Exception {
        LocalDate today = LocalDate.now(CAMPUS_ZONE);
        LocalDate tomorrow = today.plusDays(1);
        String expectedTodayVer = "SHOWCASE-FIXED-" + today.toString().replace("-", "");
        String expectedTomorrowVer = "SHOWCASE-FIXED-" + tomorrow.toString().replace("-", "");

        String listToday = mockMvc.perform(get("/api/v1/resource/rooms")
                        .param("date", today.toString())
                        .param("slot", "S3")
                        .param("page", "1")
                        .param("pageSize", "20")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2))
                .andExpect(jsonPath("$.data.items[0].roomId").value("B2-A102"))
                .andExpect(jsonPath("$.data.items[0].eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.items[0].reason").value("NO_NOTICE"))
                .andExpect(jsonPath("$.data.items[1].roomId").value("B2-B204"))
                .andExpect(jsonPath("$.data.items[1].eligibility").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.items[1].reason").value(nullValue()))
                .andExpect(jsonPath("$.data.items[1].temporarilyClosed").value(false))
                .andExpect(jsonPath("$.data.items[1].noticeVersion").value(expectedTodayVer))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonNode listJson = objectMapper.readTree(listToday).path("data");
        String snap1 = listJson.path("snapshotVersion").asText();
        String listTodayAgain = mockMvc.perform(get("/api/v1/resource/rooms")
                        .param("date", today.toString())
                        .param("slot", "S3")
                        .param("page", "1")
                        .param("pageSize", "20")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(objectMapper.readTree(listTodayAgain).path("data").path("snapshotVersion").asText())
                .isEqualTo(snap1);

        String singleTomorrow = mockMvc.perform(get("/api/v1/resource/rooms/B2-B204/eligibility")
                        .param("date", tomorrow.toString())
                        .param("slot", "S3")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("AVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value(nullValue()))
                .andExpect(jsonPath("$.data.noticeVersion").value(expectedTomorrowVer))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);

        JsonNode singleData = objectMapper.readTree(singleTomorrow).path("data");
        Instant now = Instant.now();
        Instant validFrom = OffsetDateTime.parse(singleData.path("validFrom").asText()).toInstant();
        Instant validTo = OffsetDateTime.parse(singleData.path("validTo").asText()).toInstant();
        assertThat(singleData.path("validFrom").asText()).endsWith("+08:00");
        assertThat(singleData.path("validTo").asText()).endsWith("+08:00");
        assertThat(validFrom).isBeforeOrEqualTo(now);
        assertThat(validTo).isAfter(now);
    }

    @Test
    void shouldStillRespectTemporaryCloseAndLeavePatrolApiUnchanged() throws Exception {
        ClassroomEntity showcaseRoom = classroomRepository.findByRoomId("B2-B204").orElseThrow();
        showcaseRoom.setTemporarilyClosed(true);
        showcaseRoom.setCloseReason("临时检修");
        classroomRepository.save(showcaseRoom);

        LocalDate today = LocalDate.now(CAMPUS_ZONE);
        mockMvc.perform(get("/api/v1/resource/rooms/B2-B204/eligibility")
                        .param("date", today.toString())
                        .param("slot", "S3")
                        .header("Authorization", "Bearer service-b-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.eligibility").value("UNAVAILABLE"))
                .andExpect(jsonPath("$.data.reason").value("CLOSED"));

        mockMvc.perform(get("/api/v1/resource/health/notices")
                        .param("date", today.toString())
                        .param("slot", "S3")
                        .header("Authorization", "Bearer service-e-token"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.total").value(2));
    }

    private static ClassroomEntity buildRoom(String roomId,
                                             String buildingId,
                                             short floor,
                                             String roomNo,
                                             String academicName,
                                             boolean closed) {
        ClassroomEntity room = new ClassroomEntity();
        room.setRoomId(roomId);
        room.setBuildingId(buildingId);
        room.setFloorNo(floor);
        room.setRoomNo(roomNo);
        room.setAcademicVenueName(academicName);
        room.setVenueCategory("公用多媒体");
        room.setEnabled(true);
        room.setTemporarilyClosed(closed);
        return room;
    }

    private void saveDbLayout(String roomId, int version, String posId, BigDecimal x, BigDecimal y) {
        SeatLayoutEntity layout = new SeatLayoutEntity();
        layout.setRoomId(roomId);
        layout.setLayoutVersion(version);
        layout.setStatus("PUBLISHED");
        layout.setCapacity(1);
        layout.setGridRows(10);
        layout.setGridCols(10);
        layout.setChangeSummary("db seed");
        layout.setPublishedBy("admin-resource-01");
        layout.setPublishedAt(Instant.parse("2026-12-20T00:00:00Z"));
        seatLayoutRepository.save(layout);

        SeatPositionEntity pos = new SeatPositionEntity();
        pos.setRoomId(roomId);
        pos.setLayoutVersion(version);
        pos.setPosId(posId);
        pos.setRowNo(1);
        pos.setColNo(1);
        pos.setCoordX(x);
        pos.setCoordY(y);
        seatPositionRepository.save(pos);
    }

    private static Path createTempLayoutsFile() {
        try {
            Path file = Files.createTempFile("showcase-layouts-", ".json");
            String json = """
                    {
                      "B2-B204": {
                        "gridRows": 9,
                        "gridCols": 16,
                        "seats": [
                          {"posId": "P-B2B204-V1-0801", "row": 8, "col": 1, "x": 0.05, "y": 0.8, "prevPosId": null},
                          {"posId": "P-B2B204-V1-0802", "row": 8, "col": 2, "x": 0.11, "y": 0.8, "prevPosId": null}
                        ]
                      }
                    }
                    """;
            Files.writeString(file, json, StandardCharsets.UTF_8);
            file.toFile().deleteOnExit();
            return file;
        } catch (Exception ex) {
            throw new IllegalStateException("创建临时展示布局测试文件失败", ex);
        }
    }
}
