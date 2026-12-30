package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.application.StudentAccountService;
import cn.edu.cumt.campus.search.application.StudentAuthSession;
import cn.edu.cumt.campus.search.application.StudentChatHistoryService;
import cn.edu.cumt.campus.search.application.StudentChatHistoryView;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.student.StudentAccount;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class StudentAccountControllerTest {

    private static final String STUDENT_TOKEN = "student-token";
    private static final String ADMIN_TOKEN = "admin-token";
    private static final String SESSION = "session-abc";

    private StudentAccountService service;
    private StudentChatHistoryService historyService;
    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @BeforeEach
    void setUp() {
        SearchProperties properties = new SearchProperties();
        SearchProperties.TokenPrincipal student = new SearchProperties.TokenPrincipal();
        student.setOperatorId("student01");
        student.setRole("STUDENT");
        SearchProperties.TokenPrincipal admin = new SearchProperties.TokenPrincipal();
        admin.setOperatorId("admin01");
        admin.setRole("RESOURCE_ADMIN");
        properties.getAuth().getTokens().put(STUDENT_TOKEN, student);
        properties.getAuth().getTokens().put(ADMIN_TOKEN, admin);

        service = mock(StudentAccountService.class);
        historyService = mock(StudentChatHistoryService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(
                        new StudentAccountController(service), new StudentChatHistoryController(historyService))
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(new SimpleBearerAuthFilter(properties, new ObjectMapper()))
                .build();
    }

    @Test
    void nonStudentGatewayRoleIsForbidden() throws Exception {
        mockMvc.perform(get("/api/v1/search/student/me")
                        .header("Authorization", "Bearer " + ADMIN_TOKEN))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
    }

    @Test
    void registerReturnsTokenAndProfileWithoutPasswordHash() throws Exception {
        StudentAccount account = new StudentAccount("u-1", "20261234", "张三", "preset:panda", Instant.parse("2026-12-27T12:00:00Z"));
        when(service.register("20261234", "张三", "secret1", "secret1", "preset:panda"))
                .thenReturn(new StudentAuthSession("raw-token", Instant.parse("2027-01-26T12:00:00Z"), account));

        mockMvc.perform(post("/api/v1/search/student/register")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "register-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentNo\":\"20261234\",\"name\":\"张三\",\"password\":\"secret1\",\"confirmPassword\":\"secret1\",\"avatar\":\"preset:panda\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.token").value("raw-token"))
                .andExpect(jsonPath("$.data.student.name").value("张三"))
                .andExpect(jsonPath("$.data.student.avatar").value("preset:panda"))
                .andExpect(jsonPath("$.data.student.passwordHash").doesNotExist());
    }

    @Test
    void unknownFieldIsRejectedBeforeServiceCall() throws Exception {
        mockMvc.perform(post("/api/v1/search/student/login")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "login-1")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentNo\":\"20261234\",\"password\":\"secret1\",\"extra\":1}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }

    @Test
    void writeEndpointsRequireIdempotencyKey() throws Exception {
        mockMvc.perform(post("/api/v1/search/student/register")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"studentNo\":\"20261234\",\"name\":\"张三\",\"password\":\"secret1\",\"confirmPassword\":\"secret1\",\"avatar\":\"preset:panda\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001))
                .andExpect(jsonPath("$.message").value("缺少必填请求头: Idempotency-Key"));
    }

    @Test
    void meRequiresValidStudentSession() throws Exception {
        when(service.me(SESSION)).thenThrow(new BizException(ErrorCode.UNAUTHORIZED, "登录状态已失效，请重新登录"));

        mockMvc.perform(get("/api/v1/search/student/me")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Student-Session", SESSION))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
    }

    @Test
    void updateProfileAndHistoryEndpointsForwardSessionHeader() throws Exception {
        StudentAccount updated = new StudentAccount("u-1", "20261234", "张三丰", "preset:fox", Instant.parse("2026-12-27T12:00:00Z"));
        when(service.updateProfile(SESSION, "张三丰", "preset:fox")).thenReturn(updated);
        ArrayNode messages = objectMapper.createArrayNode();
        messages.addObject().put("id", 1).put("role", "user").put("text", "明天10点博二有座吗");
        when(historyService.saveChatHistory(eq(SESSION), any(), eq("s-1")))
                .thenReturn(new StudentChatHistoryView(messages, "s-1"));
        when(historyService.getChatHistory(SESSION)).thenReturn(new StudentChatHistoryView(messages, "s-1"));

        mockMvc.perform(patch("/api/v1/search/student/profile")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "profile-1")
                        .header("X-Student-Session", SESSION)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"张三丰\",\"avatar\":\"preset:fox\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.name").value("张三丰"))
                .andExpect(jsonPath("$.data.avatar").value("preset:fox"));

        mockMvc.perform(put("/api/v1/search/student/chat-history")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "history-1")
                        .header("X-Student-Session", SESSION)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"messages\":[{\"id\":1,\"role\":\"user\",\"text\":\"明天10点博二有座吗\"}],\"anonymousSessionId\":\"s-1\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messages[0].text").value("明天10点博二有座吗"))
                .andExpect(jsonPath("$.data.anonymousSessionId").value("s-1"));

        mockMvc.perform(get("/api/v1/search/student/chat-history")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("X-Student-Session", SESSION))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.messages[0].role").value("user"));
    }
}