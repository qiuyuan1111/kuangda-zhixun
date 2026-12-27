package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.ExternalSeatConditionService;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.ExternalRepairResult;
import cn.edu.cumt.campus.governance.domain.SeatConditionPage;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 外部维修座位状态查询与修复回传接口（IF-E-05/IF-E-06）。
 */
@RestController
public class ExternalSeatConditionController {

    private final ExternalSeatConditionService service;

    /**
     * 创建 {@link ExternalSeatConditionController} 实例并注入所需依赖。
     *
     * @param service 入参 {@code service}
     */
    public ExternalSeatConditionController(ExternalSeatConditionService service) {
        this.service = service;
    }

    /**
     * 外部维修回传请求体（修复时间与证据）。
     */
    public record RepairReportRequest(String repairedAt, String evidence) {
    }

    /**
     * 查询授权教室在时间区间内的座位完好/故障状态时间线（IF-E-05）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param roomId 教室标识
     * @param from 范围起始时间（UTC）
     * @param to 范围结束时间（UTC）
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/open/v1/seat-conditions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<SeatConditionPage>> seatConditions(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "from", required = false) String from,
            @RequestParam(value = "to", required = false) String to,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        SeatConditionPage result = service.getSeatConditions(authorization, roomId, from, to, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }

    /**
     * 返回已修复（REPAIRED）且版本递增的工单副本。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param conditionId 故障项编号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/open/v1/seat-conditions/{conditionId}/repaired",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<ExternalRepairResult>> repaired(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("conditionId") String conditionId,
            @RequestBody(required = false) RepairReportRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        ExternalRepairResult result = service.reportRepaired(
                authorization, idempotencyKey, conditionId, request.repairedAt(), request.evidence(), traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }
}
