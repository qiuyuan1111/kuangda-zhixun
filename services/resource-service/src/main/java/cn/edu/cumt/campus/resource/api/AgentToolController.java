package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.AgentToolQueryUseCase;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * 方案 A 只读 Agent 业务工具接口（A-API-25 ~ A-API-28）：
 * 供统一业务 Agent（SERVICE_C）及资源管理员（RESOURCE_ADMIN）调用，严格只读零写入。
 */
@RestController
@RequestMapping("/api/v1/resource/agent-tools")
public class AgentToolController {

    private static final String DEFAULT_PAGE = "1";
    private static final String DEFAULT_PAGE_SIZE = "20";

    private final AgentToolQueryUseCase queryUseCase;

    /**
     * 构造 {@link AgentToolController} 实例。
     */
    public AgentToolController(AgentToolQueryUseCase queryUseCase) {
        this.queryUseCase = queryUseCase;
    }

    /** A-API-25 公告只读分页查询（默认仅返回 PUBLISHED）。 */
    @GetMapping("/notices")
    public ApiResponse<Map<String, Object>> listNotices(
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            @RequestParam(value = "slot", required = false) String slot,
            @RequestParam(value = "periodPair", required = false) String periodPair,
            @RequestParam(value = "buildingId", required = false) String buildingId,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "venueCategory", required = false) String venueCategory,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        AuthContext.Principal principal = AuthContext.get();
        Map<String, Object> data = queryUseCase.listNotices(
                parseOptionalDate(date, "date"),
                parseOptionalDate(from, "from"),
                parseOptionalDate(to, "to"),
                slot,
                periodPair,
                buildingId,
                roomId,
                venueCategory,
                status,
                page,
                pageSize
        );
        return ApiResponse.ok(principal.traceId(), data);
    }

    /** A-API-26 公告只读详情与结构化异常摘要。 */
    @GetMapping("/notices/{noticeId}")
    public ApiResponse<Map<String, Object>> getNoticeDetail(@PathVariable("noticeId") String noticeId) {
        AuthContext.Principal principal = AuthContext.get();
        return ApiResponse.ok(principal.traceId(), queryUseCase.getNoticeDetail(noticeId));
    }

    /** A-API-27 教室布局无 posId 只读摘要。 */
    @GetMapping("/rooms/{roomId}/layout-summary")
    public ApiResponse<Map<String, Object>> getRoomLayoutSummary(@PathVariable("roomId") String roomId) {
        AuthContext.Principal principal = AuthContext.get();
        return ApiResponse.ok(principal.traceId(), queryUseCase.getRoomLayoutSummary(roomId));
    }

    /** A-API-28 采集任务只读查询（脱敏，不含个人信息与幂等键）。 */
    @GetMapping("/collection-tasks")
    public ApiResponse<Map<String, Object>> listCollectionTasks(
            @RequestParam(value = "roundId", required = false) String roundId,
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "buildingId", required = false) String buildingId,
            @RequestParam(value = "stage", required = false) String stage,
            @RequestParam(value = "sourceType", required = false) String sourceType,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        AuthContext.Principal principal = AuthContext.get();
        Map<String, Object> data = queryUseCase.listCollectionTasks(
                roundId,
                parseOptionalDate(date, "date"),
                buildingId,
                stage,
                sourceType,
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
