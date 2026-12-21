package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.application.AgentChatCommand;
import cn.edu.cumt.campus.search.application.AgentChatService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.agent.AgentDonePayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentEventName;
import cn.edu.cumt.campus.search.domain.model.agent.AgentFallbackPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentKeep;
import cn.edu.cumt.campus.search.domain.model.agent.AgentSessionPayload;
import cn.edu.cumt.campus.search.domain.model.agent.AgentStreamEvent;
import cn.edu.cumt.campus.search.domain.model.agent.FallbackReason;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.LocalDate;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * IF-C-02 接口层约定（API-C-T019/T020/T021/T028）：鉴权 401、角色 403、参数 400、限流 429 与 SSE 帧格式。
 */
class AgentChatControllerTest {

    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";
    private static final String STUDENT_TOKEN = "student-token";
    private static final String ADMIN_TOKEN = "admin-token";

    private AgentChatService service;
    private SearchProperties properties;
    private ObjectMapper objectMapper;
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

        objectMapper = new ObjectMapper().findAndRegisterModules()
                .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        service = mock(AgentChatService.class);
        AgentChatController controller = new AgentChatController(
                service, new UserRateLimiter(properties), objectMapper);
        SimpleBearerAuthFilter filter = new SimpleBearerAuthFilter(properties, new ObjectMapper());
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(filter)
                .build();
    }

    @Test
    void missingTokenIs401AndEchoesTraceHeader() throws Exception {
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\"}")
                        .header("Idempotency-Key", "k-1")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isUnauthorized())
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(jsonPath("$.code").value(40101))
                .andExpect(jsonPath("$.traceId").value(TRACE))
                .andExpect(jsonPath("$.data").isEmpty());
    }

    @Test
    void nonStudentRoleIs403() throws Exception {
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\"}")
                        .header("Authorization", "Bearer " + ADMIN_TOKEN)
                        .header("Idempotency-Key", "k-2")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301))
                .andExpect(jsonPath("$.traceId").value(TRACE));
        verify(service, never()).chat(any(), anyString(), anyString());
    }

    @Test
    void missingOrTooLongMessageIs400() throws Exception {
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"   \"}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        String tooLong = "{\"message\":\"" + "a".repeat(501) + "\"}";
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(tooLong)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-3"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void missingIdempotencyKeyOrUnknownFieldIs400() throws Exception {
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\"}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\",\"hack\":1}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-4"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void malformedJsonIs400() throws Exception {
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{not-json")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-5"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void rateLimitExceededIs429() throws Exception {
        properties.getRateLimit().setPerSecond(1);
        MvcResult result = mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\"}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-6"))
                .andExpect(status().isOk())
                .andReturn();
        result.getAsyncResult(5000);
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\"}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-6"))
                .andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value(42901));
    }

    @Test
    void serviceBizExceptionReturnsJsonEnvelopeBeforeStreaming() throws Exception {
        when(service.chat(any(AgentChatCommand.class), eq("stu-1"), eq(TRACE)))
                .thenThrow(new BizException(ErrorCode.CONFLICT, "幂等键已用于不同请求内容"));

        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\"}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-7")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value(40901))
                .andExpect(jsonPath("$.traceId").value(TRACE));
    }

    @Test
    void successReturnsSseFramesInOrder() throws Exception {
        when(service.chat(any(AgentChatCommand.class), eq("stu-1"), eq(TRACE))).thenReturn(List.of(
                new AgentStreamEvent(AgentEventName.SESSION, new AgentSessionPayload("sess-9", TRACE)),
                new AgentStreamEvent(AgentEventName.FALLBACK, new AgentFallbackPayload(
                        FallbackReason.NO_VALID_DATA, "没有找到符合条件的教室", new AgentKeep(
                        LocalDate.parse("2026-12-18"), "S3", null, 5, null, null, null, null))),
                new AgentStreamEvent(AgentEventName.DONE, new AgentDonePayload("sess-9", TRACE))
        ));

        MvcResult result = mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3至少5个空座\",\"anonymousSessionId\":\"sess-9\"}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-8")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "text/event-stream;charset=UTF-8"))
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andReturn();
        result.getAsyncResult(5000);
        mockMvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .asyncDispatch(result))
                .andExpect(status().isOk());

        String body = result.getResponse().getContentAsString();
        assertTrue(body.contains("event: session\n"));
        assertTrue(body.contains("event: fallback\n"));
        assertTrue(body.contains("event: done\n"));
        assertTrue(body.indexOf("event: session") < body.indexOf("event: fallback"));
        assertTrue(body.indexOf("event: fallback") < body.indexOf("event: done"));

        String[] frames = body.split("\n\n");
        assertEquals(3, frames.length);
        for (String frame : frames) {
            assertTrue(frame.startsWith("event: ") && frame.contains("\ndata: "),
                    "每个 SSE 帧须包含 event 与 data: " + frame);
            String data = frame.substring(frame.indexOf("data: ") + "data: ".length());
            JsonNode node = objectMapper.readTree(data);
            assertTrue(node.isObject());
        }
        assertFalse(body.contains("candidates"));
        assertTrue(body.contains("\"reason\":\"NO_VALID_DATA\""));
        JsonNode fallbackData = objectMapper.readTree(frames[1].substring(frames[1].indexOf("data: ") + 6));
        JsonNode keep = fallbackData.get("keep");
        assertTrue(keep.isObject());
        assertEquals("2026-12-18", keep.get("date").asText());
        assertEquals("S3", keep.get("slot").asText());
        assertEquals(5, keep.get("minFree").asInt());
        assertFalse(keep.has("building"), "未识别字段不得输出 null，应省略");
        assertFalse(keep.has("startPlace"));
        assertFalse(keep.has("arriveAt"));
        assertFalse(keep.has("sameBuildingOnly"));
        assertFalse(keep.has("walkLimit"));
    }

    @Test
    void anonymousSessionIdWithControlCharactersIs400() throws Exception {
        mockMvc.perform(post("/api/v1/search/agent/chat")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"message\":\"明天S3教1楼有空座吗\",\"anonymousSessionId\":\"sess-1\\nINFO forged\"}")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-9"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        verify(service, never()).chat(any(), anyString(), anyString());
    }
}
