package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.RelationService;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.RelationDecisionResult;
import cn.edu.cumt.campus.governance.domain.RelationPage;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 同座位反馈关联查询与处置接口（E-API-17/E-API-18）。
 */
@RestController
public class RelationController {

    private final RelationService relationService;

    /**
     * 创建 {@link RelationController} 实例并注入所需依赖。
     *
     * @param relationService 入参 {@code relationService}
     */
    public RelationController(RelationService relationService) {
        this.relationService = relationService;
    }

    /**
     * 关联处置请求体（动作与原因）。
     */
    public record DecisionRequest(String action, String reason) {
    }

    /**
     * 查询工单的同座位重复反馈关联（E-API-17）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param ticketNo 工单号
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/relations",
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<RelationPage>> relations(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("ticketNo") String ticketNo,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        RelationPage result = relationService.getRelations(authorization, ticketNo, traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }

    /**
     * 处置待确认的工单关联（E-API-18），支持幂等重放。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param relationId 关联记录编号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/relations/{relationId}/decision",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<RelationDecisionResult>> decide(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("relationId") String relationId,
            @RequestBody(required = false) DecisionRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        RelationDecisionResult result = relationService.decide(
                authorization, idempotencyKey, relationId, request.action(), request.reason(), traceId);
        return ResponseEntity.ok().body(ApiResponse.ok(traceId, result));
    }
}
