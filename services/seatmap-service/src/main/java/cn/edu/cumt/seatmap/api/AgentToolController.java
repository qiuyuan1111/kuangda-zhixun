package cn.edu.cumt.seatmap.api;

import cn.edu.cumt.seatmap.application.AgentSeatTools;
import cn.edu.cumt.seatmap.application.AgentSeatTools.Tool;
import cn.edu.cumt.seatmap.domain.RoomSlot;
import jakarta.servlet.http.HttpServletRequest;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.security.Principal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

@RestController
@RequestMapping(path = "/api/v1/seatmap/agent-tools/rooms/{roomId}", produces = "application/json")
public final class AgentToolController {
    private static final Logger LOG = LoggerFactory.getLogger(AgentToolController.class);
    private static final Pattern ROOM = Pattern.compile("[a-zA-Z0-9][a-zA-Z0-9_-]{0,63}");
    private static final Pattern SLOT = Pattern.compile("S(?:[1-9]|1[0-2])|1-2|3-4|5-6|7-8|9-10|11-12");
    private static final Pattern POSITIVE_DECIMAL = Pattern.compile("[1-9][0-9]{0,9}");
    private static final Set<String> QUERY = Set.of("date", "slot", "expectedLayoutVersion");
    private static final Set<String> WITH_MIN = Set.of("date", "slot", "expectedLayoutVersion", "minFree");
    private static final String REASON_HEADER = "X-Reason-Code";
    private static final String CURRENT_LAYOUT_HEADER = "X-Current-Layout-Version";
    private static final long MAX_LAYOUT_VERSION = 0xffff_ffffL;
    private final AgentToolController.IdentityResolver identities;
    private final AgentSeatTools tools;

    /** 由服务端认证上下文适配，不能从客户端身份头生成调用者。 */
    public interface IdentityResolver {
        AgentSeatTools.Access resolve(Principal principal, String roomId);
    }

    public record Response(int code, String message, UUID traceId, AgentSeatTools.Result data) {}

    public AgentToolController(IdentityResolver identities, AgentSeatTools tools) {
        this.identities = identities;
        this.tools = tools;
    }

    @GetMapping("/availability")
    public ResponseEntity<?> availability(@PathVariable String roomId, @RequestParam MultiValueMap<String, String> args,
                                          HttpServletRequest request, Principal principal) {
        return run(Tool.AVAILABILITY, roomId, args, request, principal);
    }

    @GetMapping("/seat-map")
    public ResponseEntity<?> seatMap(@PathVariable String roomId, @RequestParam MultiValueMap<String, String> args,
                                     HttpServletRequest request, Principal principal) {
        return run(Tool.SEAT_MAP, roomId, args, request, principal);
    }

    @GetMapping("/context")
    public ResponseEntity<?> context(@PathVariable String roomId, @RequestParam MultiValueMap<String, String> args,
                                     HttpServletRequest request, Principal principal) {
        return run(Tool.CONTEXT, roomId, args, request, principal);
    }

    private ResponseEntity<?> run(Tool tool, String roomId, MultiValueMap<String, String> args,
                                  HttpServletRequest request, Principal principal) {
        long started = System.nanoTime();
        UUID traceId;
        try {
            traceId = DetailErrorAdvice.trace(request);
        } catch (IllegalArgumentException malformed) {
            return error(tool, 40001, UUID.randomUUID(), started, AgentSeatTools.FailureReason.INVALID_PARAMETER,
                    null);
        }
        AgentSeatTools.Access access = identities == null ? null : identities.resolve(principal, roomId);
        if (access == null) {
            return error(tool, 40101, traceId, started, AgentSeatTools.FailureReason.UNAUTHENTICATED, null);
        }
        RoomSlot query;
        Integer minFree = null;
        Long expectedLayoutVersion = null;
        try {
            Set<String> allowed = tool == Tool.AVAILABILITY ? WITH_MIN : QUERY;
            if (!allowed.containsAll(args.keySet()) || !ROOM.matcher(roomId).matches()
                    || request.getContentLengthLong() > 0 || request.getHeader("Transfer-Encoding") != null) {
                return error(tool, 40001, traceId, started, AgentSeatTools.FailureReason.INVALID_PARAMETER, null);
            }
            String date = single(args, "date");
            String slot = single(args, "slot");
            if (!date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}") || !SLOT.matcher(slot).matches()) {
                return error(tool, 40001, traceId, started, AgentSeatTools.FailureReason.INVALID_PARAMETER, null);
            }
            query = new RoomSlot(roomId, LocalDate.parse(date), slot);
            if (args.containsKey("minFree")) {
                String raw = single(args, "minFree");
                if (!raw.matches("[1-9][0-9]{0,4}")) {
                    return error(tool, 40001, traceId, started, AgentSeatTools.FailureReason.INVALID_PARAMETER,
                            null);
                }
                minFree = Integer.valueOf(raw);
            }
            if (args.containsKey("expectedLayoutVersion")) {
                String raw = single(args, "expectedLayoutVersion");
                if (!POSITIVE_DECIMAL.matcher(raw).matches()) {
                    return error(tool, 40001, traceId, started, AgentSeatTools.FailureReason.INVALID_PARAMETER,
                            null);
                }
                long version = Long.parseLong(raw);
                if (version > MAX_LAYOUT_VERSION) {
                    return error(tool, 40001, traceId, started, AgentSeatTools.FailureReason.INVALID_PARAMETER,
                            null);
                }
                expectedLayoutVersion = version;
            }
        } catch (IllegalArgumentException | DateTimeParseException malformed) {
            return error(tool, 40001, traceId, started, AgentSeatTools.FailureReason.INVALID_PARAMETER, null);
        }

        var result = tools.query(access, tool, query, minFree, expectedLayoutVersion, traceId);
        if (result instanceof AgentSeatTools.Failure failure) {
            return error(tool, failure.denial().code, traceId, started, failure.reason(),
                    failure.currentLayoutVersion());
        }
        audit(tool, traceId, 0, null, started);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(DetailErrorAdvice.TRACE, traceId.toString()).body(new Response(0, "ok", traceId, result));
    }

    private static String single(MultiValueMap<String, String> args, String key) {
        List<String> values = args.get(key);
        if (values == null || values.size() != 1 || values.getFirst() == null || values.getFirst().isBlank()) {
            throw new IllegalArgumentException("参数必须且只能出现一次");
        }
        return values.getFirst();
    }

    private static ResponseEntity<?> error(Tool tool, int code, UUID id, long started,
                                           AgentSeatTools.FailureReason reason, Long currentLayoutVersion) {
        audit(tool, id, code, reason, started);
        var response = DetailErrorAdvice.error(code, id);
        var headers = new HttpHeaders();
        headers.putAll(response.getHeaders());
        headers.set(REASON_HEADER, reason.name());
        if (currentLayoutVersion != null) {
            headers.set(CURRENT_LAYOUT_HEADER, Long.toString(currentLayoutVersion));
        }
        return ResponseEntity.status(response.getStatusCode()).headers(headers)
                .cacheControl(CacheControl.noStore()).body(response.getBody());
    }

    private static void audit(Tool tool, UUID traceId, int code, AgentSeatTools.FailureReason reason,
                              long started) {
        LOG.info("seatmap.agent-tools traceId={} tool={} code={} reasonCode={} durationMs={}",
                traceId, tool, code, reason == null ? "-" : reason.name(),
                (System.nanoTime() - started) / 1_000_000);
    }
}
