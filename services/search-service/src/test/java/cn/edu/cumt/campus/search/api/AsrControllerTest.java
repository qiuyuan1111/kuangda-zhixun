package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.application.AsrTranscriptionService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.SimpleBearerAuthFilter;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * IF-C-03 接口层约定（API-C-T030~T033/T036）：鉴权 401、角色 403、参数 400、ASR 不可用 503、成功数据字段。
 */
class AsrControllerTest {

    private static final String TRACE = "550e8400-e29b-41d4-a716-446655440000";
    private static final String STUDENT_TOKEN = "student-token";
    private static final String ADMIN_TOKEN = "admin-token";

    private AsrTranscriptionService service;
    private MockMvc mockMvc;
    private MockMultipartFile audio;

    @BeforeEach
    void setUp() {
        SearchProperties properties = new SearchProperties();
        SearchProperties.TokenPrincipal student = new SearchProperties.TokenPrincipal();
        student.setOperatorId("stu-1");
        student.setRole("STUDENT");
        SearchProperties.TokenPrincipal admin = new SearchProperties.TokenPrincipal();
        admin.setOperatorId("admin-1");
        admin.setRole("RESOURCE_ADMIN");
        properties.getAuth().getTokens().put(STUDENT_TOKEN, student);
        properties.getAuth().getTokens().put(ADMIN_TOKEN, admin);

        service = mock(AsrTranscriptionService.class);
        AsrController controller = new AsrController(service, new UserRateLimiter(properties), properties);
        SimpleBearerAuthFilter filter = new SimpleBearerAuthFilter(properties, new ObjectMapper());
        mockMvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler())
                .addFilters(filter)
                .build();
        audio = new MockMultipartFile("audio", "voice.wav", "audio/wav", new byte[]{1, 2, 3, 4});
    }

    @Test
    void validStudentUploadReturnsAsrDataAndTraceHeader() throws Exception {
        when(service.transcribe(any(), eq("audio/wav"), eq("voice.wav"), eq("stu-1"), eq("k-asr-1"), eq(TRACE)))
                .thenReturn(new AsrTranscript("明天上午在教一找个空教室", 0.93, 3200));

        mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(audio)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-asr-1")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isOk())
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.traceId").value(TRACE))
                .andExpect(jsonPath("$.data.text").value("明天上午在教一找个空教室"))
                .andExpect(jsonPath("$.data.confidence").value(0.93))
                .andExpect(jsonPath("$.data.durationMs").value(3200))
                .andExpect(jsonPath("$.data.candidates").doesNotExist());
    }

    @Test
    void missingTokenIs401AndWrongRoleIs403() throws Exception {
        mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(audio)
                        .header("Idempotency-Key", "k-1"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value(40101));
        verify(service, never()).transcribe(any(), any(), any(), any(), any(), any());

        mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(audio)
                        .header("Authorization", "Bearer " + ADMIN_TOKEN)
                        .header("Idempotency-Key", "k-1"))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value(40301));
    }

    @Test
    void missingKeyMissingAudioOrExtraFieldsAre400() throws Exception {
        mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(audio)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(multipart("/api/v1/search/asr")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));

        mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(audio)
                        .param("extra", "1")
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-1"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
        verify(service, never()).transcribe(any(), any(), any(), any(), any(), any());
    }

    @Test
    void asrUnavailableMapsTo503AndKeepsTrace() throws Exception {
        when(service.transcribe(any(), any(), any(), eq("stu-1"), eq("k-down"), eq(TRACE)))
                .thenThrow(new BizException(ErrorCode.SERVICE_UNAVAILABLE, "语音转写服务暂时不可用，请改用文字输入或普通筛选"));

        mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(audio)
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-down")
                        .header("X-Trace-Id", TRACE))
                .andExpect(status().isServiceUnavailable())
                .andExpect(header().string("X-Trace-Id", TRACE))
                .andExpect(jsonPath("$.code").value(50301))
                .andExpect(jsonPath("$.traceId").value(TRACE))
                .andExpect(jsonPath("$.data").doesNotExist());
    }

    @Test
    void invalidAudioFromServiceIs40001() throws Exception {
        when(service.transcribe(any(), any(), any(), eq("stu-1"), anyString(), anyString()))
                .thenThrow(new BizException(ErrorCode.BAD_REQUEST, "音频时长超过 10 秒，请重录或改用文字输入"));

        mockMvc.perform(multipart("/api/v1/search/asr")
                        .file(new MockMultipartFile("audio", "long.wav", "audio/wav", new byte[]{1, 2}))
                        .header("Authorization", "Bearer " + STUDENT_TOKEN)
                        .header("Idempotency-Key", "k-long"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value(40001));
    }
}