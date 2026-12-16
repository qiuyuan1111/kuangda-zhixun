package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.application.DetailPage;
import cn.edu.cumt.seatmap.application.SeatMapQuery;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Caller;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Denial;
import cn.edu.cumt.seatmap.application.SeatMapQuery.Recommendation;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import com.fasterxml.jackson.annotation.JsonInclude;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.UUID;

@RestController
public final class DetailController {
    /** 由服务端认证上下文适配。无有效身份时返回 null，不能从客户端身份头生成 Caller。 */
    public interface IdentityResolver {
        Caller resolve(Principal principal, String roomId);
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    public record Response(int code, String message, UUID traceId, DetailPage.Detail data) {}

    private static final String TRACE = "X-Trace-Id";
    private final IdentityResolver identities;
    private final SeatMapQuery query;

    public DetailController(IdentityResolver identities, SeatMapQuery query) {
        this.identities = identities;
        this.query = query;
    }

    @GetMapping(path = "/api/v1/seatmap/rooms/{roomId}", produces = "application/json")
    public ResponseEntity<Response> detail(@PathVariable String roomId,
                                           @RequestParam MultiValueMap<String, String> params,
                                           @RequestHeader HttpHeaders headers, Principal principal) {
        UUID traceId = UUID.randomUUID();
        RoomSlot requested;
        Recommendation recommendation;
        try {
            if (headers.containsKey(TRACE)) {
                String trace = single(headers, TRACE, true);
                UUID parsed = UUID.fromString(trace);
                if (!parsed.toString().equalsIgnoreCase(trace)) {
                    throw new IllegalArgumentException();
                }
                traceId = parsed;
            }
            String date = single(params, "date", true);
            String slot = single(params, "slot", true);
            if (roomId.isBlank() || roomId.codePointCount(0, roomId.length()) > 64
                    || !date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
                throw new IllegalArgumentException();
            }
            requested = new RoomSlot(roomId, LocalDate.parse(date), slot);
            recommendation = new Recommendation(single(params, "recommendId", false),
                    single(params, "tideRuleVersion", false), single(params, "floorCostVersion", false));
        } catch (IllegalArgumentException | DateTimeParseException invalid) {
            return error(400, 40001, "参数缺失或格式错误", traceId);
        }

        Caller caller = principal == null ? null : identities.resolve(principal, roomId);
        return switch (query.query(caller, requested, recommendation, traceId)) {
            case Denial.UNAUTHENTICATED -> error(401, Denial.UNAUTHENTICATED.code, "未登录或令牌失效", traceId);
            case Denial.FORBIDDEN -> error(403, Denial.FORBIDDEN.code, "角色或对象越权", traceId);
            case Denial.ROOM_UNAVAILABLE -> error(403, Denial.ROOM_UNAVAILABLE.code, "教室当前不可用", traceId);
            case DetailPage page -> ResponseEntity.ok().header(TRACE, traceId.toString())
                    .header("X-Page-Id", page.pageId())
                    .body(new Response(0, "ok", traceId, page.detail()));
        };
    }

    private static String single(MultiValueMap<String, String> values, String name, boolean required) {
        List<String> items = values.get(name);
        if (items == null && !required) {
            return null;
        }
        if (items == null || items.size() != 1 || items.getFirst().isBlank()) {
            throw new IllegalArgumentException();
        }
        return items.getFirst();
    }

    private static ResponseEntity<Response> error(int status, int code, String message, UUID traceId) {
        return ResponseEntity.status(status).header(TRACE, traceId.toString())
                .body(new Response(code, message, traceId, null));
    }
}
