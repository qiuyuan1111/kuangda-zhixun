package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.application.FeedbackContextService;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import com.fasterxml.jackson.annotation.JsonFormat;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.security.Principal;
import java.time.OffsetDateTime;
import java.util.Enumeration;
import java.util.UUID;

/** D-API-05：仅根据服务端身份、页面映射、A 资格与当前布局签发反馈上下文。 */
@RestController
public final class FeedbackContextController {
    private static final Logger LOG = LoggerFactory.getLogger(FeedbackContextController.class);
    private static final int MAX_BODY = 8192;
    private static final long MAX_VERSION = 0xffff_ffffL;
    private static final ObjectMapper JSON = JsonMapper.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
            .build();

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Response(int code, String message, UUID traceId, Data data) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Data(String ctx, @JsonFormat(shape = JsonFormat.Shape.STRING) OffsetDateTime expiresAt) {}

    private record Payload(String seatKey, long layoutVersion) {}

    private final DetailController.IdentityResolver identities;
    private final FeedbackContextService service;

    public FeedbackContextController(DetailController.IdentityResolver identities, FeedbackContextService service) {
        this.identities = identities;
        this.service = service;
    }

    @PostMapping(path = "/api/v1/seatmap/rooms/{roomId}/feedback-contexts",
            produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<Response> issue(@PathVariable String roomId, HttpServletRequest request,
                                          Principal principal) {
        UUID traceId;
        try {
            traceId = DetailErrorAdvice.trace(request);
        } catch (IllegalArgumentException malformed) {
            return error(40001, UUID.randomUUID());
        }
        String pageId = singleHeader(request, "X-Page-Id");
        String idempotencyKey = singleHeader(request, "Idempotency-Key");
        if (!identifier(roomId, 64) || !identifier(pageId, 128) || !identifier(idempotencyKey, 128)) {
            return error(40001, traceId);
        }
        Payload payload;
        try {
            payload = payload(request);
        } catch (IllegalArgumentException invalid) {
            return error(40001, traceId);
        }
        try {
            Caller caller = principal == null ? null : identities.resolve(principal, roomId);
            return switch (service.issue(caller, roomId, pageId, idempotencyKey, payload.seatKey(),
                    payload.layoutVersion(), traceId)) {
                case FeedbackContextService.Denial denial -> error(denial.code, traceId);
                case FeedbackContextService.Issued issued -> ResponseEntity.ok()
                        .contentType(MediaType.APPLICATION_JSON)
                        .header(DetailErrorAdvice.TRACE, traceId.toString())
                        .body(new Response(0, "ok", traceId, new Data(issued.ctx(), issued.expiresAt())));
            };
        } catch (DataAccessException | TransactionException unavailable) {
            logFailure(traceId, 50301, unavailable);
            return error(50301, traceId);
        } catch (RuntimeException failure) {
            logFailure(traceId, 50001, failure);
            return error(50001, traceId);
        }
    }

    private static String singleHeader(HttpServletRequest request, String name) {
        Enumeration<String> values = request.getHeaders(name);
        if (values == null || !values.hasMoreElements()) {
            return null;
        }
        String value = values.nextElement();
        return values.hasMoreElements() ? null : value;
    }

    private static Payload payload(HttpServletRequest request) {
        byte[] body;
        try {
            body = request.getInputStream().readNBytes(MAX_BODY + 1);
        } catch (IOException unreadable) {
            throw new IllegalArgumentException();
        }
        if (body.length == 0 || body.length > MAX_BODY) {
            throw new IllegalArgumentException();
        }
        JsonNode root;
        try {
            root = JSON.readTree(body);
        } catch (IOException malformed) {
            throw new IllegalArgumentException();
        }
        if (root == null || !root.isObject() || root.size() != 2
                || !root.has("seatKey") || !root.has("layoutVersion")) {
            throw new IllegalArgumentException();
        }
        JsonNode seatKey = root.get("seatKey");
        JsonNode version = root.get("layoutVersion");
        if (seatKey == null || !seatKey.isTextual() || !identifier(seatKey.textValue(), 128)
                || version == null || !version.isIntegralNumber() || !version.canConvertToLong()) {
            throw new IllegalArgumentException();
        }
        long layoutVersion = version.longValue();
        if (layoutVersion < 1 || layoutVersion > MAX_VERSION) {
            throw new IllegalArgumentException();
        }
        return new Payload(seatKey.textValue(), layoutVersion);
    }

    private static boolean identifier(String value, int max) {
        return value != null && !value.isBlank()
                && value.codePointCount(0, value.length()) <= max
                && value.chars().noneMatch(Character::isISOControl);
    }

    private static void logFailure(UUID traceId, int code, RuntimeException failure) {
        LOG.atError().addKeyValue("service", "seatmap-service")
                .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                .addKeyValue("traceId", traceId).addKeyValue("event", "FEEDBACK_CONTEXT_FAILED")
                .addKeyValue("route", "/api/v1/seatmap/rooms/{roomId}/feedback-contexts")
                .addKeyValue("code", code).addKeyValue("status", code / 100)
                .addKeyValue("outcome", "FAILURE").addKeyValue("exception", failure.getClass().getSimpleName())
                .log("反馈上下文请求失败");
    }

    private static ResponseEntity<Response> error(int code, UUID traceId) {
        String message = switch (code) {
            case 40001 -> "参数缺失或格式错误";
            case 40101 -> "未登录或令牌失效";
            case 40301 -> "角色或对象越权";
            case 40302 -> "教室当前不可用";
            case 40401 -> "资源不存在";
            case 40901 -> "页面或布局版本冲突，请刷新";
            case 42901 -> "请求过于频繁";
            case 50301 -> "依赖服务暂不可用";
            case 50001 -> "服务内部错误";
            default -> throw new IllegalArgumentException("未知的反馈上下文错误码");
        };
        return ResponseEntity.status(code / 100).contentType(MediaType.APPLICATION_JSON)
                .header(DetailErrorAdvice.TRACE, traceId.toString())
                .body(new Response(code, message, traceId, null));
    }
}
