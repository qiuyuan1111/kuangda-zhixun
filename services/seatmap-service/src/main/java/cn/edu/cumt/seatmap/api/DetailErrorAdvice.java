package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.api.DetailController.Response;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.TypeMismatchException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.UUID;

/** IF-D-01 的统一错误信封。只返回冻结文案，不透传异常、上游响应体或请求参数。 */
@RestControllerAdvice
public final class DetailErrorAdvice {
    static final String TRACE = "X-Trace-Id";
    private static final String TRACE_ATTRIBUTE = DetailErrorAdvice.class.getName() + ".trace";
    private static final Logger LOG = LoggerFactory.getLogger(DetailErrorAdvice.class);

    static UUID trace(HttpServletRequest request) {
        if (request.getAttribute(TRACE_ATTRIBUTE) instanceof UUID known) {
            return known;
        }
        var values = request.getHeaders(TRACE);
        UUID id;
        if (values.hasMoreElements()) {
            String value = values.nextElement();
            id = UUID.fromString(value);
            if (values.hasMoreElements() || !id.toString().equalsIgnoreCase(value)) {
                throw new IllegalArgumentException("追踪标识无效");
            }
        } else {
            id = UUID.randomUUID();
        }
        request.setAttribute(TRACE_ATTRIBUTE, id);
        return id;
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Response> handle(Exception failure, HttpServletRequest request) throws Exception {
        UUID traceId;
        try {
            traceId = trace(request);
        } catch (IllegalArgumentException invalidTrace) {
            return error(40001, UUID.randomUUID());
        }
        int code = switch (failure) {
            case ErrorResponse http -> switch (http.getStatusCode().value()) {
                case 400, 401, 403, 404, 409, 429, 500, 503 -> http.getStatusCode().value() * 100 + 1;
                default -> throw failure; // 其他 HTTP 语义（如 405）仍由 Spring 处理。
            };
            case TypeMismatchException binding -> 40001;
            case DataAccessException data -> 50301;
            case TransactionException transaction -> 50301;
            default -> 50001;
        };
        if (code >= 50000) {
            LOG.atError().addKeyValue("service", "seatmap-service")
                    .addKeyValue("environment", System.getenv().getOrDefault("APP_ENV", "unknown"))
                    .addKeyValue("traceId", traceId).addKeyValue("event", "DETAIL_FAILED")
                    .addKeyValue("route", "/api/v1/seatmap/rooms/{roomId}")
                    .addKeyValue("code", code).addKeyValue("status", code / 100)
                    .addKeyValue("outcome", "FAILURE").addKeyValue("exception", failure.getClass().getSimpleName())
                    .log("座位详情请求失败");
        }
        if (code == 42901 && failure instanceof ErrorResponse http) {
            String retry = http.getHeaders().getFirst(HttpHeaders.RETRY_AFTER);
            if (retry != null && retry.matches("[0-9]{1,10}")) {
                return error(code, traceId, retry);
            }
        }
        return error(code, traceId);
    }

    static ResponseEntity<Response> error(int code, UUID traceId) {
        return error(code, traceId, null);
    }

    private static ResponseEntity<Response> error(int code, UUID traceId, String retry) {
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
            default -> throw new IllegalArgumentException("未知的详情错误码");
        };
        var response = ResponseEntity.status(code / 100).contentType(MediaType.APPLICATION_JSON)
                .header(TRACE, traceId.toString());
        if (retry != null) {
            response.header(HttpHeaders.RETRY_AFTER, retry);
        }
        return response.body(new Response(code, message, traceId, null));
    }
}
