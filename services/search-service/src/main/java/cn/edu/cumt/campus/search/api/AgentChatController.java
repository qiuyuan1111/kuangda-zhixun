package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.application.AgentChatCommand;
import cn.edu.cumt.campus.search.application.AgentChatService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.agent.AgentStreamEvent;
import cn.edu.cumt.campus.search.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.StreamingResponseBody;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * IF-C-02 POST /api/v1/search/agent/chat —— 流式自然语言寻座（SSE）。
 * 建流前鉴权/角色/参数/限流/幂等失败返回统一 JSON 错误信封；建流后异常以 fallback / rejected 事件表达。
 */
@RestController
@RequestMapping("/api/v1/search")
public class AgentChatController {

    private static final String ALLOWED_FIELD_MESSAGE = "message";
    private static final String ALLOWED_FIELD_SESSION = "anonymousSessionId";
    private static final int MAX_MESSAGE_LENGTH = 500;
    private static final int MAX_KEY_LENGTH = 128;

    private final AgentChatService agentChatService;
    private final UserRateLimiter rateLimiter;
    private final ObjectMapper objectMapper;

    public AgentChatController(AgentChatService agentChatService,
                               UserRateLimiter rateLimiter,
                               ObjectMapper objectMapper) {
        this.agentChatService = agentChatService;
        this.rateLimiter = rateLimiter;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/agent/chat",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<StreamingResponseBody> chat(
            @RequestBody Map<String, Object> body,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) {
        AuthContext.Principal principal = AuthContext.get();
        String traceId = principal != null && principal.traceId() != null
                ? principal.traceId() : UUID.randomUUID().toString();

        if (principal == null || principal.role() == null || !"STUDENT".equals(principal.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅普通学生可调用自然语言寻座");
        }
        if (!rateLimiter.tryAcquire(principal.operatorId())) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "请求过于频繁，请稍后重试");
        }

        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填请求头: Idempotency-Key");
        }
        if (idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "Idempotency-Key 长度非法（1~128）");
        }
        if (body == null) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求体不能为空");
        }
        Set<String> unknown = new LinkedHashSet<>(body.keySet());
        unknown.remove(ALLOWED_FIELD_MESSAGE);
        unknown.remove(ALLOWED_FIELD_SESSION);
        if (!unknown.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求包含未定义字段");
        }
        Object messageRaw = body.get(ALLOWED_FIELD_MESSAGE);
        if (!(messageRaw instanceof String message) || message.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "message 必须为非空字符串");
        }
        if (message.length() > MAX_MESSAGE_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "message 长度非法（1~500）");
        }
        String sessionId = null;
        if (body.containsKey(ALLOWED_FIELD_SESSION) && body.get(ALLOWED_FIELD_SESSION) != null) {
            Object sessionRaw = body.get(ALLOWED_FIELD_SESSION);
            if (!(sessionRaw instanceof String s) || s.isBlank()) {
                throw new BizException(ErrorCode.BAD_REQUEST, "anonymousSessionId 必须为非空字符串");
            }
            if (s.length() > MAX_KEY_LENGTH) {
                throw new BizException(ErrorCode.BAD_REQUEST, "anonymousSessionId 长度非法（1~128）");
            }
            if (containsControlChar(s)) {
                throw new BizException(ErrorCode.BAD_REQUEST, "anonymousSessionId 包含非法控制字符");
            }
            sessionId = s;
        }

        AgentChatCommand command = new AgentChatCommand(message, sessionId, idempotencyKey);
        List<AgentStreamEvent> events = agentChatService.chat(command, principal.operatorId(), traceId);

        StreamingResponseBody stream = out -> {
            for (AgentStreamEvent event : events) {
                String frame = encodeFrame(event);
                out.write(frame.getBytes(StandardCharsets.UTF_8));
                out.flush();
            }
        };
        return ResponseEntity.ok()
                .contentType(new MediaType(MediaType.TEXT_EVENT_STREAM, StandardCharsets.UTF_8))
                .cacheControl(CacheControl.noCache())
                .header(HttpHeaders.CONNECTION, "keep-alive")
                .header("X-Accel-Buffering", "no")
                .header("X-Trace-Id", traceId)
                .body(stream);
    }

    private static boolean containsControlChar(String value) {
        return value.codePoints().anyMatch(cp -> Character.isISOControl(cp) || cp == 0x2028 || cp == 0x2029);
    }

    private String encodeFrame(AgentStreamEvent event) {
        try {
            String data = objectMapper.writeValueAsString(event.payload());
            return "event: " + event.name().wireName() + "\n" + "data: " + data + "\n\n";
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("事件序列化失败", ex);
        }
    }
}
