package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.application.ReplayPage;
import cn.edu.cumt.seatmap.application.SeatMapReplay;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

@RestController
public final class ReplayController {
    private static final Logger LOG = LoggerFactory.getLogger(ReplayController.class);
    private static final String AT_PATTERN =
            "[0-9]{4}-[0-9]{2}-[0-9]{2}T[0-9]{2}:[0-9]{2}:[0-9]{2}(\\.[0-9]{1,9})?(Z|[+-][0-9]{2}:[0-9]{2})";

    public interface IdentityResolver {
        SeatMapReplay.Caller resolve(Principal principal, String roomId);
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Response(int code, String message, UUID traceId, ReplayPage data) {}

    private final IdentityResolver identities;
    private final SeatMapReplay replay;

    public ReplayController(IdentityResolver identities, SeatMapReplay replay) {
        this.identities = identities;
        this.replay = replay;
    }

    @GetMapping(path = "/api/v1/seatmap/rooms/{roomId}/replay", produces = "application/json")
    public ResponseEntity<Response> replay(@PathVariable String roomId,
                                           @RequestParam MultiValueMap<String, String> params,
                                           HttpServletRequest request, Principal principal) {
        UUID traceId;
        try {
            traceId = DetailErrorAdvice.trace(request);
        } catch (IllegalArgumentException malformed) {
            return error(40001, UUID.randomUUID());
        }
        if (roomId == null || roomId.isBlank() || roomId.codePointCount(0, roomId.length()) > 64) {
            return error(40001, traceId);
        }
        OffsetDateTime at;
        try {
            List<String> values = params.get("at");
            if (values == null || values.size() != 1 || values.getFirst().isBlank()
                    || !values.getFirst().matches(AT_PATTERN)) {
                throw new IllegalArgumentException();
            }
            at = OffsetDateTime.parse(values.getFirst()).truncatedTo(ChronoUnit.MILLIS);
        } catch (DateTimeParseException | IllegalArgumentException invalid) {
            return error(40001, traceId);
        }
        SeatMapReplay.Caller caller = principal == null || identities == null
                ? null : identities.resolve(principal, roomId);
        try {
            return switch (replay.replay(caller, roomId, at, traceId)) {
                case SeatMapReplay.Denial denial -> error(denial.code, traceId);
                case ReplayPage page -> ResponseEntity.ok()
                        .header(DetailErrorAdvice.TRACE, traceId.toString())
                        .body(new Response(0, "ok", traceId, page));
            };
        } catch (DataAccessException | TransactionException unavailable) {
            return error(50301, traceId);
        } catch (RuntimeException failure) {
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("traceId", traceId)
                    .addKeyValue("event", "REPLAY_FAILED")
                    .addKeyValue("route", "/api/v1/seatmap/rooms/{roomId}/replay")
                    .addKeyValue("code", 50001).addKeyValue("status", 500)
                    .addKeyValue("outcome", "FAILURE")
                    .addKeyValue("exception", failure.getClass().getSimpleName())
                    .log("历史回放请求失败");
            return error(50001, traceId);
        }
    }

    private static ResponseEntity<Response> error(int code, UUID traceId) {
        String message = switch (code) {
            case 40001 -> "参数缺失或格式错误";
            case 40101 -> "未登录或令牌失效";
            case 40301 -> "角色或对象越权";
            case 40401 -> "该时间点无记录";
            case 40901 -> "页面或布局版本冲突，请刷新";
            case 42901 -> "请求过于频繁";
            case 50001 -> "服务内部错误";
            case 50301 -> "依赖服务暂不可用";
            default -> throw new IllegalArgumentException("未知的回放错误码");
        };
        return ResponseEntity.status(code / 100).contentType(MediaType.APPLICATION_JSON)
                .header(DetailErrorAdvice.TRACE, traceId.toString())
                .body(new Response(code, message, traceId, null));
    }
}
