package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.application.CandidateQueryService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.RoomCandidate;
import cn.edu.cumt.campus.search.domain.model.RoomListResult;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * IF-C-01 接口层约定：鉴权 401、角色 403、参数 400、楼宇 404、限流 429 与成功 200 的 X-Trace-Id 回传。
 */
class RoomControllerTest {

    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";
    private static final String STUDENT_TOKEN = "student-token";
    private static final String ADMIN_TOKEN = "admin-token";

    private CandidateQueryService service;
    private SearchProperties properties;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        properties = new SearchProperties();
        SearchProperties.TokenPrincipal student = new SearchProperties.TokenPrincipal();
        student.setOperatorId("stu-1");
        student.setRole("STUDENT");
        SearchProperties.TokenPrincipal admin = new SearchProperties.TokenPrincipal();
        admin.setOperatorId("admin-1");
        admin.setRole("RESOURCE_ADMIN");
        properties.getAuth().getTokens().put(STUDENT_TOKEN, student);
        properties.getAuth().getTokens().put(ADMIN_TOKEN, admin);

        service = mock(CandidateQueryService.class);
        RoomController controller = new RoomController(service, new UserRateLimiter(properties));
        SimpleBearerAuthFilter filter = new SimpleBearerAuthFilter(properties, new ObjectMapper());
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(filter)
                .build();
    }

    @Test
    void missingTokenIs401AndEchoesTraceHeader() throws Exception {
        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(jsonPath("$.code").value(40101))
                .andExpect(jsonPath("$.traceId").value(TRACE))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void nonStudentRoleIs403() throws Exception {
        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .header("Authorization", "Bearer " + ADMIN_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301))
                .andExpect(jsonPath("$.traceId").value(TRACE));
    }

    @Test
    void missingOrIllegalParamsAre400() throws Exception {
        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("slot", "S3")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3").param("page", "0")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3").param("pageSize", "101")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3").param("sort", "UNKNOWN")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void unknownBuildingIs404() throws Exception {
        when(service.query(any(), anyString())).thenThrow(new BizException(ErrorCode.NOT_FOUND, "楼宇不存在或已停用"));
        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3").param("building", "XX")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.traceId").value(TRACE));
    }

    @Test
    void overRateLimitIs429() throws Exception {
        properties.getRateLimit().setPerSecond(1);
        when(service.query(any(), anyString())).thenReturn(new RoomListResult(List.of(), 1, 20, 0, "rule", List.of()));
        for (int i = 0; i < 2; i++) {
            var result = mockMvc.perform(get("/api/v1/search/rooms")
                    .param("date", "2026-12-17").param("slot", "S3")
                    .header("Authorization", "Bearer " + STUDENT_TOKEN));
            if (i == 0) {
                result.andExpect(status().isOk());
            } else {
                result.andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value(42901));
            }
        }
    }

    @Test
    void successReturnsContractShapeAndTraceId() throws Exception {
        RoomCandidate candidate = new RoomCandidate(
                "J1-305", "J1", 3, "305", "AVAILABLE", "S3-S4",
                12, null, null, "rule");
        when(service.query(any(), anyString())).thenReturn(
                new RoomListResult(List.of(candidate), 1, 20, 1, "rule", List.of()));
        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.traceId").value(TRACE))
                .andExpect(jsonPath("$.data.items[0].roomId").value("J1-305"))
                .andExpect(jsonPath("$.data.items[0].noticeSlot").value("S3-S4"))
                .andExpect(jsonPath("$.data.total").value(1));
    }

    @Test
    void sortRuleIsEchoedAndSortParamDefaultsOrPassesThrough() throws Exception {
        String rule = "可推荐空座数降序；并列按教学楼编码、房间号升序；未知置末";
        RoomCandidate candidate = new RoomCandidate(
                "J1-305", "J1", 3, "305", "AVAILABLE", "S3-S4",
                12, null, null, rule);
        when(service.query(any(), anyString())).thenReturn(
                new RoomListResult(List.of(candidate), 1, 20, 1, rule, List.of()));

        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.sortRule").value(rule))
                .andExpect(jsonPath("$.data.items[0].sortRule").value(rule));

        org.mockito.ArgumentCaptor<cn.edu.cumt.campus.search.domain.model.CandidateQuery> captor =
                org.mockito.ArgumentCaptor.forClass(cn.edu.cumt.campus.search.domain.model.CandidateQuery.class);
        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(service, org.mockito.Mockito.atLeastOnce()).query(captor.capture(), anyString());
        org.junit.jupiter.api.Assertions.assertEquals("FREE_DESC", captor.getValue().sort());

        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .param("sort", "LOCATION_ASC")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isOk());
        org.mockito.Mockito.verify(service, org.mockito.Mockito.atLeastOnce()).query(captor.capture(), anyString());
        org.junit.jupiter.api.Assertions.assertEquals("LOCATION_ASC", captor.getValue().sort());
    }

    @Test
    void invalidTraceIdIsNormalizedToUuid() throws Exception {
        when(service.query(any(), anyString())).thenReturn(new RoomListResult(List.of(), 1, 20, 0, "rule", List.of()));
        mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", "not-a-uuid"))
                .andExpect(status().isOk())
                .andExpect(header().exists("X-Trace-Id"))
                .andExpect(jsonPath("$.traceId").isString());
        // 归一化后的 traceId 必须是 UUID 格式，且与响应体 traceId 一致
        var mvcResult = mockMvc.perform(get("/api/v1/search/rooms")
                        .param("date", "2026-12-17").param("slot", "S3")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", "not-a-uuid"))
                .andReturn();
        String normalized = mvcResult.getResponse().getHeader("X-Trace-Id");
        UUID.fromString(normalized);
        org.junit.jupiter.api.Assertions.assertTrue(
                mvcResult.getResponse().getContentAsString().contains(normalized));
    }
}
