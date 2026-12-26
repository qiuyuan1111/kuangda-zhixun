package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.TicketWorkflowService;
import cn.edu.cumt.campus.governance.domain.AdminTicketPage;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.TicketDetailView;
import cn.edu.cumt.campus.governance.domain.TicketTransitionResult;
import cn.edu.cumt.campus.governance.domain.VerifyTransitionResult;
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
 * 管理员工单查询与受理、核实、修复、布局映射、关闭、移交及回执接口。
 */
@RestController
public class TicketWorkflowController {

    private final TicketWorkflowService ticketWorkflowService;

    /**
     * 创建 {@link TicketWorkflowController} 实例并注入所需依赖。
     *
     * @param ticketWorkflowService 入参 {@code ticketWorkflowService}
     */
    public TicketWorkflowController(TicketWorkflowService ticketWorkflowService) {
        this.ticketWorkflowService = ticketWorkflowService;
    }

    /**
     * 仅携带工单期望版本号的请求体。
     */
    public record VersionRequest(Long version) {
    }

    /**
     * 工单核实请求体（版本、是否影响使用、结论与证据）。
     */
    public record VerifyRequest(Long version, Boolean affectsUse, String conclusion, String evidence) {
    }

    /**
     * 工单修复请求体（版本、故障项编号、证据与结论）。
     */
    public record RepairRequest(Long version, String conditionId, String evidence, String conclusion) {
    }

    /**
     * 工单布局映射请求体（版本、新布局/位置、可靠性与证据）。
     */
    public record LayoutMappingRequest(
            Long version,
            Long newLayoutVersion,
            String newPosId,
            Boolean reliable,
            String evidence
    ) {
    }

    /**
     * 工单关闭请求体（版本、结论与关闭原因）。
     */
    public record CloseRequest(Long version, String conclusion, String closeReason) {
    }

    /**
     * 公告错误移交请求体（版本、公告版本、日期、时段与证据）。
     */
    public record HandoverRequest(
            Long version,
            String noticeVersion,
            String date,
            String slot,
            String evidence
    ) {
    }

    /**
     * 公告错误移交回执请求体（版本、接收人、回执时间、结论与新公告版本）。
     */
    public record HandoverReceiptRequest(
            Long version,
            String receiverId,
            String receivedAt,
            String conclusion,
            String newNoticeVersion
    ) {
    }

    /**
     * 分页查询管理员工单（E-API-08）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param roomId 教室标识
     * @param status 状态过滤条件
     * @param type 问题类型过滤条件
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/api/v1/governance/tickets", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<AdminTicketPage>> list(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "pageSize", required = false) Integer pageSize,
            @RequestParam(value = "roomId", required = false) String roomId,
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "type", required = false) String type,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        AdminTicketPage result = ticketWorkflowService.listTickets(
                authorization, page, pageSize, roomId, status, type, traceId);
        return ok(traceId, result);
    }

    /**
     * 查询工单详情、审计明细与核实证据（E-API-09）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param ticketNo 工单号
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/api/v1/governance/tickets/{ticketNo}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<TicketDetailView>> detail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("ticketNo") String ticketNo,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        TicketDetailView result = ticketWorkflowService.getTicket(authorization, ticketNo, traceId);
        return ok(traceId, result);
    }

    /**
     * 受理待处理工单（E-API-10）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/accept",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<TicketTransitionResult>> accept(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("ticketNo") String ticketNo,
            @RequestBody(required = false) VersionRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        TicketTransitionResult result = ticketWorkflowService.accept(
                authorization, idempotencyKey, ticketNo, request.version(), traceId);
        return ok(traceId, result);
    }

    /**
     * 核实工单（E-API-11）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/verify",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<VerifyTransitionResult>> verify(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("ticketNo") String ticketNo,
            @RequestBody(required = false) VerifyRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        VerifyTransitionResult result = ticketWorkflowService.verify(
                authorization, idempotencyKey, ticketNo, request.version(), request.affectsUse(),
                request.conclusion(), request.evidence(), traceId);
        return ok(traceId, result);
    }

    /**
     * 修复工单故障项（E-API-12）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/repair",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<TicketTransitionResult>> repair(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("ticketNo") String ticketNo,
            @RequestBody(required = false) RepairRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        TicketTransitionResult result = ticketWorkflowService.repair(
                authorization, idempotencyKey, ticketNo, request.version(), request.conditionId(),
                request.evidence(), request.conclusion(), traceId);
        return ok(traceId, result);
    }

    /**
     * 登记工单布局映射（E-API-16）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/layout-mapping",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<TicketTransitionResult>> layoutMapping(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("ticketNo") String ticketNo,
            @RequestBody(required = false) LayoutMappingRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        TicketTransitionResult result = ticketWorkflowService.layoutMapping(
                authorization, idempotencyKey, ticketNo, request.version(), request.newLayoutVersion(),
                request.newPosId(), request.reliable(), request.evidence(), traceId);
        return ok(traceId, result);
    }

    /**
     * 关闭工单（E-API-13）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/close",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<TicketTransitionResult>> close(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("ticketNo") String ticketNo,
            @RequestBody(required = false) CloseRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        TicketTransitionResult result = ticketWorkflowService.close(
                authorization, idempotencyKey, ticketNo, request.version(),
                request.conclusion(), request.closeReason(), traceId);
        return ok(traceId, result);
    }

    /**
     * 登记公告错误人工移交（E-API-14）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/handover",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<TicketTransitionResult>> handover(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("ticketNo") String ticketNo,
            @RequestBody(required = false) HandoverRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        TicketTransitionResult result = ticketWorkflowService.handover(
                authorization, idempotencyKey, ticketNo, request.version(), request.noticeVersion(),
                request.date(), request.slot(), request.evidence(), traceId);
        return ok(traceId, result);
    }

    /**
     * 登记公告错误人工移交回执（E-API-15）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param ticketNo 工单号
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
    @PostMapping(
            path = "/api/v1/governance/tickets/{ticketNo}/handover-receipt",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<TicketTransitionResult>> handoverReceipt(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @PathVariable("ticketNo") String ticketNo,
            @RequestBody(required = false) HandoverReceiptRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        TicketTransitionResult result = ticketWorkflowService.handoverReceipt(
                authorization, idempotencyKey, ticketNo, request.version(), request.receiverId(),
                request.receivedAt(), request.conclusion(), request.newNoticeVersion(), traceId);
        return ok(traceId, result);
    }

    private ResponseEntity<ApiResponse<TicketTransitionResult>> ok(
            String traceId,
            TicketTransitionResult result
    ) {
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }

    private ResponseEntity<ApiResponse<VerifyTransitionResult>> ok(
            String traceId,
            VerifyTransitionResult result
    ) {
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }

    private ResponseEntity<ApiResponse<AdminTicketPage>> ok(String traceId, AdminTicketPage result) {
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }

    private ResponseEntity<ApiResponse<TicketDetailView>> ok(String traceId, TicketDetailView result) {
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }
}
