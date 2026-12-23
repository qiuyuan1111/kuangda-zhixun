package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.GovernanceAndRulesUseCase;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * 开放规则、校历映射、审计追溯与公告错误移交接口（IF-A-11a/b、A-API-20~24）。
 */
@RestController
@RequestMapping("/api/v1/resource")
public class ResourceGovernanceController {

    private static final String DEFAULT_PAGE = "1";
    private static final String DEFAULT_PAGE_SIZE = "20";

    private final GovernanceAndRulesUseCase useCase;

    public ResourceGovernanceController(GovernanceAndRulesUseCase useCase) {
        this.useCase = useCase;
    }

    /** IF-A-11a：读取当前或指定版本开放规则。 */
    @GetMapping("/opening-rules")
    public ApiResponse<Map<String, Object>> getOpeningRules(
            @RequestParam(value = "version", required = false) String version) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.getOpeningRules(version));
    }

    /** IF-A-11b：发布新版开放规则。 */
    @PutMapping("/opening-rules")
    public ApiResponse<Map<String, Object>> putOpeningRules(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.putOpeningRules(body, idempotencyKey));
    }

    /** A-API-20：查询校历与教学周映射。 */
    @GetMapping("/calendars")
    public ApiResponse<Map<String, Object>> listCalendars(
            @RequestParam(value = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam(value = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(value = "termCode", required = false) String termCode) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.listCalendars(from, to, termCode));
    }

    /** A-API-21：新增或更新单日校历映射。 */
    @PutMapping("/calendars/{calendarDate}")
    public ApiResponse<Map<String, Object>> upsertCalendarDate(
            @PathVariable("calendarDate") @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate calendarDate,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.upsertCalendarDate(calendarDate, body, idempotencyKey));
    }

    /** A-API-22：分页查询只追加审计日志。 */
    @GetMapping("/audit-logs")
    public ApiResponse<Map<String, Object>> listAuditLogs(
            @RequestParam(value = "noticeId", required = false) String noticeId,
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam(value = "targetId", required = false) String targetId,
            @RequestParam(value = "traceId", required = false) String traceId,
            @RequestParam(value = "from", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant from,
            @RequestParam(value = "to", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) Instant to,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        return ApiResponse.ok(AuthContext.getTraceId(),
                useCase.listAuditLogs(noticeId, taskId, targetId, traceId, from, to, page, pageSize));
    }

    /** A-API-23：登记模块 E 移交的公告错误核查线索。 */
    @PostMapping("/notice-handovers")
    public ApiResponse<Map<String, Object>> receiveNoticeHandover(
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.receiveNoticeHandover(body, idempotencyKey));
    }

    /** A-API-24：签收并处置公告错误移交工单。 */
    @PostMapping("/notice-handovers/{ticketNo}/resolve")
    public ApiResponse<Map<String, Object>> resolveNoticeHandover(
            @PathVariable("ticketNo") String ticketNo,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody Map<String, Object> body) {
        return ApiResponse.ok(AuthContext.getTraceId(), useCase.resolveNoticeHandover(ticketNo, body, idempotencyKey));
    }
}
