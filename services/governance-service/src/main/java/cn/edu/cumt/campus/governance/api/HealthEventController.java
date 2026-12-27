package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.HealthDiagnosisService;
import cn.edu.cumt.campus.governance.domain.HealthEventDetailView;
import cn.edu.cumt.campus.governance.domain.HealthEventPage;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 健康事件列表与详情查询接口（E-API-20/E-API-21）。
 */
@RestController
public class HealthEventController {

    private final HealthDiagnosisService healthDiagnosisService;

    /**
     * 创建 {@link HealthEventController} 实例并注入所需依赖。
     *
     * @param healthDiagnosisService 入参 {@code healthDiagnosisService}
     */
    public HealthEventController(HealthDiagnosisService healthDiagnosisService) {
        this.healthDiagnosisService = healthDiagnosisService;
    }

    /**
     * 分页查询健康事件列表（E-API-20）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param roomId 教室标识
     * @param status 状态过滤条件
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/api/v1/governance/health-events", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<HealthEventPage>> list(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "pageSize", required = false) Integer pageSize,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "status", required = false) String status,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        HealthEventPage result = healthDiagnosisService.listEvents(
                authorization, page, pageSize, roomId, status, traceId);
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }

    /**
     * 查询健康事件详情与日志轨迹（E-API-21）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param eventId 健康事件标识
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/api/v1/governance/health-events/{eventId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<HealthEventDetailView>> detail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("eventId") String eventId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        HealthEventDetailView result = healthDiagnosisService.getEvent(authorization, eventId, traceId);
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }
}
