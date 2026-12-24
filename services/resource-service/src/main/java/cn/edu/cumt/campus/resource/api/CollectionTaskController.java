package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.CollectionTaskUseCase;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.infrastructure.persistence.entity.CollectionTaskEntity;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import org.springframework.data.domain.Page;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * A-API-17 / A-API-18 / A-API-19 采集任务登记、双阶段状态推进与续传台账接口
 * （严格对齐 contracts/openapi/module-a.yaml，零未登记端点）。
 */
@RestController
@RequestMapping("/api/v1/resource/collection-tasks")
public class CollectionTaskController {

    private static final String DEFAULT_PAGE = "1";
    private static final String DEFAULT_PAGE_SIZE = "20";
    private static final int MIN_PAGE = 1;
    private static final int MIN_PAGE_SIZE = 1;
    private static final int MAX_PAGE_SIZE = 100;

    private final CollectionTaskUseCase taskUseCase;

    public CollectionTaskController(CollectionTaskUseCase taskUseCase) {
        this.taskUseCase = taskUseCase;
    }

    /** A-API-17：在筛选查询教务系统前登记采集任务。 */
    @PostMapping
    public ApiResponse<CollectionTaskUseCase.CreateTaskResponse> registerTask(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CollectionTaskUseCase.CreateTaskRequest request) {
        AuthContext.Principal p = requireCollectorOrAdmin();
        return ApiResponse.ok(p.traceId(),
                taskUseCase.registerTask(request, idempotencyKey, p.operatorId(), p.role(), p.traceId()));
    }

    /** A-API-18：上报采集双阶段状态并幂等触发失败兜底。 */
    @PatchMapping("/{taskId}/stage")
    public ApiResponse<CollectionTaskUseCase.ReportStageResponse> reportStage(
            @PathVariable("taskId") String taskId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody CollectionTaskUseCase.ReportStageRequest request) {
        AuthContext.Principal p = requireCollectorOrAdmin();
        return ApiResponse.ok(p.traceId(),
                taskUseCase.reportStage(taskId, request, idempotencyKey, p.operatorId(), p.role(), p.traceId()));
    }

    /** A-API-19：按轮次、日期或阶段分页查询采集任务台账。 */
    @GetMapping
    public ApiResponse<Map<String, Object>> listTasks(
            @RequestParam(value = "roundId", required = false) String roundId,
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "stage", required = false) String stage,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        AuthContext.Principal p = requireCollectorOrAdmin();
        if (pageSize > MAX_PAGE_SIZE || pageSize < MIN_PAGE_SIZE || page < MIN_PAGE) {
            throw new BizException(ErrorCode.BAD_REQUEST, "分页参数非法（page>=1, 1<=pageSize<=100）");
        }
        LocalDate parsedDate = (date != null && !date.isBlank()) ? LocalDate.parse(date) : null;
        Page<CollectionTaskEntity> result = taskUseCase.listTasks(roundId, parsedDate, stage, page, pageSize);
        List<Map<String, Object>> items = result.getContent().stream().map(t -> {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("taskId", t.getTaskId());
            item.put("roundId", t.getRoundId());
            item.put("targetDate", t.getTargetDate().toString());
            item.put("buildingId", t.getBuildingId());
            item.put("periodPair", t.getPeriodPair());
            item.put("stage", t.getStage());
            item.put("uploadIdempotencyKey", t.getUploadIdempotencyKey());
            item.put("fallbackStrategy", t.getFallbackStrategy());
            return item;
        }).toList();

        return ApiResponse.ok(p.traceId(), Map.of(
                "items", items,
                "page", page,
                "pageSize", pageSize,
                "total", result.getTotalElements()
        ));
    }

    private AuthContext.Principal requireCollectorOrAdmin() {
        AuthContext.Principal p = AuthContext.get();
        if (p == null || (!p.hasRole("COLLECTOR_SVC") && !p.hasRole("RESOURCE_ADMIN"))) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅采集服务或资源管理员可访问该接口（40301）");
        }
        return p;
    }
}
