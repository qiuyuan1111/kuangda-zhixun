package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.application.NearbySearchService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.NearbyBuilding;
import cn.edu.cumt.campus.search.domain.model.NearbyResult;
import cn.edu.cumt.campus.search.domain.model.NearbyRoomItem;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * IF-C-04 接口层约定：鉴权 401/403、参数 400、起点楼 404、限流 429 与成功 200 的统一响应体/X-Trace-Id。
 */
class NearbyControllerTest {

    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";
    private static final String STUDENT_TOKEN = "student-token";
    private static final String ADMIN_TOKEN = "admin-token";

    private NearbySearchService service;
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

        service = mock(NearbySearchService.class);
        NearbyController controller = new NearbyController(service, new UserRateLimiter(properties));
        SimpleBearerAuthFilter filter = new SimpleBearerAuthFilter(properties, new ObjectMapper());
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(filter)
                .build();
    }

    @Test
    void missingTokenIs401AndNonStudentIs403() throws Exception {
        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1").param("anonymousSessionId", "anon-1")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(jsonPath("$.code").value(40101));

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1").param("anonymousSessionId", "anon-1")
                        .header("Authorization", "Bearer " + ADMIN_TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
    }

    @Test
    void illegalParamsAre400() throws Exception {
        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("anonymousSessionId", "anon-1")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1").param("anonymousSessionId", "anon-1")
                        .param("arriveAt", "2026-12-17 10:00")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1").param("anonymousSessionId", "anon-1")
                        .param("travelMode", "SUBWAY")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1").param("anonymousSessionId", "anon-1")
                        .param("sameBuildingOnly", "yes")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1").param("anonymousSessionId", "x".repeat(129))
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void unknownStartBuildingIs404() throws Exception {
        when(service.query(any(), anyString()))
                .thenThrow(new BizException(ErrorCode.NOT_FOUND, "起点楼不存在或已停用"));
        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "XX").param("anonymousSessionId", "anon-1")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(40401))
                .andExpect(jsonPath("$.traceId").value(TRACE));
    }

    @Test
    void successReturnsContractShapeAndExplicitNulls() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai"));
        NearbyResult result = new NearbyResult(
                "r-123456",
                List.of(new NearbyBuilding("J1", "教一", 8, 4, "MATRIX")),
                List.of(new NearbyRoomItem("J1-305", "J1", 3, "305", "AVAILABLE",
                        null, null, null, "INSUFFICIENT", "REALTIME", "HISTORICAL",
                        0, "楼内按楼层代价升序")),
                List.of("NO_SAMPLE", "NO_LIVE_STATE"),
                "tide-1.0", "floor-1.0", now, now.plusMinutes(15), List.of());
        when(service.query(any(), anyString())).thenReturn(result);

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1")
                        .param("arriveAt", now.plusMinutes(10).toString())
                        .param("travelMode", "WALK")
                        .param("sameBuildingOnly", "false")
                        .param("anonymousSessionId", "anon-1")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.traceId").value(TRACE))
                .andExpect(jsonPath("$.data.recommendId").value("r-123456"))
                .andExpect(jsonPath("$.data.targetBuildings[0].buildingId").value("J1"))
                .andExpect(jsonPath("$.data.targetBuildings[0].pathSource").value("MATRIX"))
                .andExpect(jsonPath("$.data.items[0].roomId").value("J1-305"))
                .andExpect(jsonPath("$.data.items[0].freeSeatNow").isEmpty())
                .andExpect(jsonPath("$.data.items[0].freeSeatLow").isEmpty())
                .andExpect(jsonPath("$.data.items[0].freeSeatHigh").isEmpty())
                .andExpect(jsonPath("$.data.degradeReason[0]").value("NO_SAMPLE"))
                .andExpect(jsonPath("$.data.tideRuleVersion").value("tide-1.0"))
                .andExpect(jsonPath("$.data.floorCostVersion").value("floor-1.0"))
                .andExpect(jsonPath("$.data.unavailableScopes").isArray());
    }

    @Test
    void overloadFallbackMessageIsPassedInEnvelopeWithCodeZero() throws Exception {
        OffsetDateTime now = OffsetDateTime.now(ZoneId.of("Asia/Shanghai"));
        NearbyResult result = new NearbyResult(
                "r-overload",
                List.of(new NearbyBuilding("J1", "教一", 8, 4, "MATRIX")),
                List.of(new NearbyRoomItem("J1-305", "J1", 3, "305", "AVAILABLE",
                        null, null, null, "INSUFFICIENT", "REALTIME", "HISTORICAL",
                        0, "楼内按楼层代价升序")),
                List.of("NO_SAMPLE"),
                "tide-1.0", "floor-1.0", now, now.plusSeconds(60), List.of(),
                NearbyResult.OVERLOAD_MESSAGE);
        when(service.query(any(), anyString())).thenReturn(result);

        mockMvc.perform(get("/api/v1/search/nearby")
                        .param("fromBuilding", "D1").param("anonymousSessionId", "anon-1")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value(NearbyResult.OVERLOAD_MESSAGE))
                .andExpect(jsonPath("$.data.generatedAt").exists())
                .andExpect(jsonPath("$.data.expiresAt").exists());
    }

    @Test
    void overRateLimitIs429() throws Exception {
        properties.getRateLimit().setPerSecond(1);
        when(service.query(any(), anyString())).thenReturn(new NearbyResult(
                "r-1", List.of(), List.of(), List.of("NO_SAMPLE"),
                "tide-1.0", "floor-1.0", OffsetDateTime.now(), OffsetDateTime.now(), List.of()));
        for (int i = 0; i < 2; i++) {
            var result = mockMvc.perform(get("/api/v1/search/nearby")
                    .param("fromBuilding", "D1").param("anonymousSessionId", "anon-1")
                    .header("Authorization", "Bearer " + STUDENT_TOKEN));
            if (i == 0) {
                result.andExpect(status().isOk());
            } else {
                result.andExpect(status().isTooManyRequests())
                        .andExpect(jsonPath("$.code").value(42901));
            }
        }
    }
}