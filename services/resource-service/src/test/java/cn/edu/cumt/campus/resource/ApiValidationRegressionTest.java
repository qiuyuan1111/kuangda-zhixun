package cn.edu.cumt.campus.resource;

import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.BuildingEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.ClassroomEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.OpeningRuleEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.SeatLayoutEntity;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.AcademicCalendarRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.BuildingRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.ClassroomRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.CollectionTaskRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.NoticeScopeStateRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.OpeningRuleRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.RoomSlotEligibilityRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatLayoutRepository;
import cn.edu.cumt.campus.resource.infrastructure.persistence.repository.SeatPositionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 复审阻塞项回归测试：A-API-13/14/16/17/18 枚举/必填/长度/未知字段/唯一性校验与 ScopeObject periods 契约范围。
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ApiValidationRegressionTest {

    @Autowired private MockMvc mockMvc;
    @Autowired private BuildingRepository buildingRepository;
    @Autowired private ClassroomRepository classroomRepository;
    @Autowired private SeatLayoutRepository seatLayoutRepository;
    @Autowired private SeatPositionRepository seatPositionRepository;
    @Autowired private OpeningRuleRepository openingRuleRepository;
    @Autowired private CollectionTaskRepository taskRepository;
    @Autowired private NoticeScopeStateRepository scopeStateRepository;
    @Autowired private RoomSlotEligibilityRepository eligibilityRepository;
    @Autowired private AcademicCalendarRepository calendarRepository;

    @BeforeEach
    void setUp() {
        eligibilityRepository.deleteAll();
        scopeStateRepository.deleteAll();
        taskRepository.deleteAll();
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
        rule.setReviewTimeoutMinutes(60);
        rule.setPrefetchHourLocal(21);
        rule.setSlotMappingJson("{}");
        rule.setValidityPolicyJson("{\"expireAtSlotEnd\":false}");
        rule.setDisablePolicyJson("{}");
        rule.setChangeReason("校验回归基线");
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
        layout.setCapacity(1);
        layout.setGridRows(1);
        layout.setGridCols(1);
        seatLayoutRepository.saveAndFlush(layout);
    }

    @Test
    void shouldValidateCollectionTaskCreateAndStageFieldsAgainstContract() throws Exception {
        String validBody = taskBody("TASK-VALID-001", "SCHEDULED", "ACADEMIC_EXCEL", "[3,4]", "20261219-0800");
        postTaskExpect(validBody, "idem-val-create-ok", 200);
        postTaskExpect(validBody.replace("\"triggerMode\":\"SCHEDULED\",", "\"unexpected\":1,\"triggerMode\":\"SCHEDULED\","),
                "idem-val-create-unknown", 40001);
        postTaskExpect(taskBody("TASK-BAD-TRIGGER", "BAD", "ACADEMIC_EXCEL", "[3,4]", "20261219-0800"),
                "idem-val-create-trigger", 40001);
        postTaskExpect(taskBody("TASK-BAD-SOURCE", "SCHEDULED", "BAD_SOURCE", "[3,4]", "20261219-0800"),
                "idem-val-create-source", 40001);
        postTaskExpect(taskBody("TASK-NO-ROUND", "SCHEDULED", "ACADEMIC_EXCEL", "[3,4]", "")
                .replace("\"roundId\":\"\",", ""), "idem-val-create-noround", 40001);
        postTaskExpect(taskBody("T".repeat(37), "SCHEDULED", "ACADEMIC_EXCEL", "[3,4]", "20261219-0800"),
                "idem-val-create-long-id", 40001);
        postTaskExpect(taskBody("TASK-BAD-PERIODS", "SCHEDULED", "ACADEMIC_EXCEL", "[3,5]", "20261219-0800"),
                "idem-val-create-periods", 40001);
        postTaskExpect(taskBody("TASK-BAD-WEEKDAY", "SCHEDULED", "ACADEMIC_EXCEL", "[3,4]", "20261219-0800")
                        .replace("\"weekday\":4", "\"weekday\":8"),
                "idem-val-create-weekday", 40001);
        postTaskExpect(taskBody("TASK-BAD-JSON-FIELD", "SCHEDULED", "ACADEMIC_EXCEL", "[3,4]", "20261219-0800")
                        .replace("\"periods\":[3,4]", "\"periods\":[3,4],\"extra\":1"),
                "idem-val-create-scope-unknown", 40001);

        // 契约 ScopeObject periods 支持 1..12（含扩展 11-12 双节段）
        postTaskExpect(taskBody("TASK-11-12-001", "SCHEDULED", "ACADEMIC_EXCEL", "[11,12]", "20261219-0800"),
                "idem-val-create-1112", 200);
        assertThat(taskRepository.findByTaskId("TASK-11-12-001").orElseThrow().getPeriodPair()).isEqualTo("11-12");

        String stageUrl = "/api/v1/resource/collection-tasks/TASK-VALID-001/stage";
        patchStageExpect(stageUrl, "{\"stage\":\"INVALID\"}", "idem-val-stage-bad", 40001);
        patchStageExpect(stageUrl, "{\"stage\":\"UPLOADING\",\"uploadIdempotencyKey\":\"" + "K".repeat(65) + "\"}",
                "idem-val-stage-long-key", 40001);
        patchStageExpect(stageUrl, "{\"stage\":\"FETCH_FAILED\",\"errorCode\":\"" + "E".repeat(33) + "\"}",
                "idem-val-stage-long-code", 40001);
        patchStageExpect(stageUrl, "{\"stage\":\"FETCH_FAILED\",\"errorMessage\":\"" + "M".repeat(513) + "\"}",
                "idem-val-stage-long-msg", 40001);
        patchStageExpect(stageUrl, "{\"stage\":\"UPLOADING\",\"fetchAttemptCount\":-1}",
                "idem-val-stage-neg-count", 40001);
        patchStageExpect(stageUrl, "{\"stage\":\"UPLOADING\",\"unexpected\":1}",
                "idem-val-stage-unknown", 40001);
        patchStageExpect(stageUrl, "{\"stage\":\"UPLOADING\"}", "idem-val-stage-ok", 200);
    }

    @Test
    void shouldValidateResourceApiFieldsUniquenessAndUnknownFields() throws Exception {
        String validBuilding = """
                {"buildingId":"B6","buildingName":"博学楼6号楼","buildingType":"TEACHING",
                 "academicBuildingCode":"博6","campus":"南湖校区"}
                """;
        postExpect("/api/v1/resource/buildings", validBuilding, "idem-val-bldg-ok", 200);
        postExpect("/api/v1/resource/buildings",
                validBuilding.replace("\"campus\":\"南湖校区\"", "\"campus\":\"南湖校区\",\"extra\":1"),
                "idem-val-bldg-unknown", 40001);
        postExpect("/api/v1/resource/buildings",
                validBuilding.replace("B6", "B7").replace("博学楼6号楼", "N".repeat(65)),
                "idem-val-bldg-longname", 40001);
        postExpect("/api/v1/resource/buildings",
                validBuilding.replace("B6", "B8").replace("\"博6\"", "\"" + "C".repeat(33) + "\""),
                "idem-val-bldg-longcode", 40001);
        postExpect("/api/v1/resource/buildings",
                validBuilding.replace("B6", "B".repeat(17)),
                "idem-val-bldg-longid", 40001);
        postExpect("/api/v1/resource/buildings",
                validBuilding.replace("\"buildingId\":\"B6\"", "\"buildingId\":\"B7\"")
                        .replace("\"academicBuildingCode\":\"博6\"", "\"academicBuildingCode\":\"博2\""),
                "idem-val-bldg-dupcode", 40901);

        String validRoom = """
                {"roomId":"B2-A303","buildingId":"B2","floor":3,"roomNo":"A303",
                 "academicVenueName":"博2-A303","venueCategory":"公用多媒体"}
                """;
        postExpect("/api/v1/resource/rooms", validRoom, "idem-val-room-ok", 200);
        postExpect("/api/v1/resource/rooms",
                validRoom.replace("B2-A303", "B2-A304").replace("\"venueCategory\":\"公用多媒体\"",
                        "\"venueCategory\":\"公用多媒体\",\"extra\":1"),
                "idem-val-room-unknown", 40001);
        postExpect("/api/v1/resource/rooms",
                validRoom.replace("B2-A303", "B2-A305").replace("\"roomNo\":\"A303\"", "\"roomNo\":\"" + "R".repeat(33) + "\""),
                "idem-val-room-longno", 40001);
        postExpect("/api/v1/resource/rooms",
                validRoom.replace("B2-A303", "B2-A306").replace("博2-A303", "V".repeat(65)),
                "idem-val-room-longvenue", 40001);
        postExpect("/api/v1/resource/rooms",
                validRoom.replace("B2-A303", "R".repeat(65)),
                "idem-val-room-longid", 40001);

        String validLayout = """
                {"baseLayoutVersion":1,"gridRows":1,"gridCols":1,"changeSummary":"首版",
                 "seats":[{"posId":"P-B2A302-V1-0101","row":1,"col":1,"x":0.08,"y":0.12,"prevPosId":null}]}
                """;
        postExpect("/api/v1/resource/rooms/B2-A302/layouts",
                validLayout.replace("\"seats\"", "\"extra\":1,\"seats\""),
                "idem-val-layout-unknown", 40001);
        postExpect("/api/v1/resource/rooms/B2-A302/layouts",
                validLayout.replace("\"首版\"", "\"" + "S".repeat(256) + "\""),
                "idem-val-layout-longsummary", 40001);
        postExpect("/api/v1/resource/rooms/B2-A302/layouts",
                validLayout.replace("P-B2A302-V1-0101", "P".repeat(65)),
                "idem-val-layout-longpos", 40001);
        postExpect("/api/v1/resource/rooms/B2-A302/layouts",
                validLayout.replace("\"prevPosId\":null", "\"prevPosId\":\"" + "Q".repeat(65) + "\""),
                "idem-val-layout-longprev", 40001);
        postExpect("/api/v1/resource/rooms/B2-A302/layouts",
                validLayout.replace("\"prevPosId\":null", "\"prevPosId\":null,\"extra\":1"),
                "idem-val-layout-seat-unknown", 40001);
        assertThat(seatLayoutRepository.count()).isEqualTo(1);

        mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-val-bldg-patch-unknown")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false,\"version\":1,\"reason\":\"x\",\"extra\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(patch("/api/v1/resource/buildings/B2")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-val-bldg-patch-longreason")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"enabled\":false,\"version\":1,\"reason\":\"" + "R".repeat(256) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(patch("/api/v1/resource/rooms/B2-A302")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-val-room-patch-unknown")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temporarilyClosed\":true,\"version\":1,\"closeReason\":\"x\",\"extra\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        mockMvc.perform(patch("/api/v1/resource/rooms/B2-A302")
                        .header("Authorization", "Bearer admin-token")
                        .header("Idempotency-Key", "idem-val-room-patch-longreason")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"temporarilyClosed\":true,\"version\":1,\"closeReason\":\"" + "R".repeat(256) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void shouldAlignScopePeriodsWithContractRangeAndDoublePeriodDomain() {
        assertThat(scope(List.of(11, 12)).toPeriodPair()).isEqualTo("11-12");
        assertThat(scope(List.of(3)).toPeriodPair()).isEqualTo("3-4");
        assertThat(scope(List.of(12)).toPeriodPair()).isEqualTo("11-12");
        assertThat(CollectionScope.parsePeriodPair("11-12")).containsExactly(11, 12);
        assertThatThrownBy(() -> scope(List.of(3, 5)).toPeriodPair())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scope(List.of(13)).toPeriodPair())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scope(List.of()).toPeriodPair())
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> scope(List.of(1, 2, 3)).toPeriodPair())
                .isInstanceOf(IllegalArgumentException.class);
    }

    private CollectionScope scope(List<Integer> periods) {
        return new CollectionScope("2026-2027-1", "南湖校区", 15, 4, "B2", "公用多媒体", periods);
    }

    private String taskBody(String taskId, String triggerMode, String sourceType,
                            String periodsJson, String roundId) {
        return """
                {"taskId":"%s","roundId":"%s","triggerMode":"%s","sourceType":"%s",
                 "targetDate":"2026-12-20","scope":{"term":"2026-2027-1","campus":"南湖校区",
                 "week":15,"weekday":4,"buildingId":"B2","venueCategory":"公用多媒体","periods":%s}}
                """.formatted(taskId, roundId, triggerMode, sourceType, periodsJson);
    }

    private void postTaskExpect(String body, String idemKey, int expectedStatus) throws Exception {
        var actions = mockMvc.perform(post("/api/v1/resource/collection-tasks")
                .header("Authorization", "Bearer collector-token")
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
        expectBusinessResult(actions, expectedStatus);
    }

    private void patchStageExpect(String url, String body, String idemKey, int expectedStatus) throws Exception {
        var actions = mockMvc.perform(patch(url)
                .header("Authorization", "Bearer collector-token")
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
        expectBusinessResult(actions, expectedStatus);
    }

    private void postExpect(String url, String body, String idemKey, int expectedStatus) throws Exception {
        var actions = mockMvc.perform(post(url)
                .header("Authorization", "Bearer admin-token")
                .header("Idempotency-Key", idemKey)
                .contentType(MediaType.APPLICATION_JSON)
                .content(body));
        expectBusinessResult(actions, expectedStatus);
    }

    private void expectBusinessResult(org.springframework.test.web.servlet.ResultActions actions,
                                      int expectedCode) throws Exception {
        if (expectedCode == 200) {
            actions.andExpect(status().isOk());
            return;
        }
        int httpStatus = expectedCode == 40901 ? 409 : 400;
        actions.andExpect(status().is(httpStatus))
                .andExpect(jsonPath("$.code").value(expectedCode));
    }
}
