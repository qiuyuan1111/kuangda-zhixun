package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.ResourceHealthPatrolUseCase;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * 面向模块 E（FR-E-009）的只读健康巡检接口（A-API-29 ~ A-API-30）：
 * 仅允许 SERVICE_E 服务身份只读调用，严格脱敏且零写入。
 */
@RestController
@RequestMapping("/api/v1/resource/health")
public class ResourceHealthPatrolController {

    private static final String DEFAULT_PAGE = "1";
    private static final String DEFAULT_PAGE_SIZE = "20";

    private final ResourceHealthPatrolUseCase patrolUseCase;

    /**
     * 构造 {@link ResourceHealthPatrolController} 实例。
     */
    public ResourceHealthPatrolController(ResourceHealthPatrolUseCase patrolUseCase) {
        this.patrolUseCase = patrolUseCase;
    }

    /**
     * A-API-29：按教室与时段查询公告健康状态（正常/过期/缺失/数据源不可用）。
     */
    @GetMapping("/notices")
    public ApiResponse<Map<String, Object>> listNoticeHealth(
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "slot", required = false) String slot,
            @RequestParam(value = "buildingId", required = false) String buildingId,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        AuthContext.Principal principal = AuthContext.get();
        Map<String, Object> data = patrolUseCase.listNoticeHealth(
                parseOptionalDate(date, "date"),
                slot,
                buildingId,
                roomId,
                page,
                pageSize
        );
        return ApiResponse.ok(principal.traceId(), data);
    }

    /**
     * A-API-30：查询脱敏采集任务健康状态（默认 latestOnly=true 先按范围取最新再按 status 过滤）。
     */
    @GetMapping("/collection-tasks")
    public ApiResponse<Map<String, Object>> listCollectionTaskHealth(
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "buildingId", required = false) String buildingId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "latestOnly", defaultValue = "true") boolean latestOnly,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        AuthContext.Principal principal = AuthContext.get();
        Map<String, Object> data = patrolUseCase.listCollectionTaskHealth(
                parseOptionalDate(date, "date"),
                parseOptionalDate(from, "from"),
                parseOptionalDate(to, "to"),
                buildingId,
                status,
                latestOnly,
                page,
                pageSize
        );
        return ApiResponse.ok(principal.traceId(), data);
    }

    private static LocalDate parseOptionalDate(String raw, String name) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (DateTimeParseException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, name + " 日期格式非法（应为 YYYY-MM-DD）");
        }
    }
}
