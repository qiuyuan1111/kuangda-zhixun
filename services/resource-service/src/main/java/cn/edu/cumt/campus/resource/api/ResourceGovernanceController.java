package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.GovernanceAndRulesUseCase;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

@RestController
@RequestMapping("/api/v1/resource")
public class ResourceGovernanceController {

    private final GovernanceAndRulesUseCase useCase;

    public ResourceGovernanceController(GovernanceAndRulesUseCase useCase) {
        this.useCase = useCase;
    }

    @GetMapping("/opening-rules")
    public ApiResponse<Map<String, Object>> getOpeningRules(
            @RequestParam(value = "version", required = false) String version) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.getOpeningRules(version));
    }

    @PutMapping("/opening-rules")
    public ApiResponse<Map<String, Object>> putOpeningRules(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.putOpeningRules(body, idempotencyKey));
    }

    @GetMapping("/calendars")
    public ApiResponse<Map<String, Object>> listCalendars(
            @RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(value = "termCode", required = false) String termCode) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.listCalendars(from, to, termCode));
    }

    @PutMapping("/calendars/{calendarDate}")
    public ApiResponse<Map<String, Object>> upsertCalendarDate(
            @PathVariable("calendarDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate calendarDate,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.upsertCalendarDate(calendarDate, body, idempotencyKey));
    }

    @GetMapping("/audit-logs")
    public ApiResponse<Map<String, Object>> listAuditLogs(
            @RequestParam(value = "noticeId", required = false) String noticeId,
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam(value = "targetId", required = false) String targetId,
            @RequestParam(value = "traceId", required = false) String traceId,
            @RequestParam(value = "from", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(value = "to", required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(value = "page", defaultValue = "1") int page,
            @RequestParam(value = "pageSize", defaultValue = "20") int pageSize) {
        return ApiResponse.ok(AuthContext.getTraceId(),
                useCase.listAuditLogs(noticeId, taskId, targetId, traceId, from, to, page, pageSize));
    }

    @PostMapping("/notice-handovers")
    public ApiResponse<Map<String, Object>> receiveNoticeHandover(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.receiveNoticeHandover(body, idempotencyKey));
    }

    @PostMapping("/notice-handovers/{ticketNo}/resolve")
    public ApiResponse<Map<String, Object>> resolveNoticeHandover(
            @PathVariable("ticketNo") String ticketNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.resolveNoticeHandover(ticketNo, body, idempotencyKey));
    }
}
