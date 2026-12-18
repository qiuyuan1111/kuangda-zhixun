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

@RestController
public class TicketWorkflowController {

    private final TicketWorkflowService ticketWorkflowService;

    public TicketWorkflowController(TicketWorkflowService ticketWorkflowService) {
        this.ticketWorkflowService = ticketWorkflowService;
    }

    public record VersionRequest(Long version) {
    }

    public record VerifyRequest(Long version, Boolean affectsUse, String conclusion, String evidence) {
    }

    public record RepairRequest(Long version, String conditionId, String evidence, String conclusion) {
    }

    public record LayoutMappingRequest(
            Long version,
            Long newLayoutVersion,
            String newPosId,
            Boolean reliable,
            String evidence
    ) {
    }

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

    private ResponseEntity<ApiResponse<TicketTransitionResult>> ok(
            String traceId,
            TicketTransitionResult result
    ) {
        return ResponseEntity.ok()
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }

    private ResponseEntity<ApiResponse<VerifyTransitionResult>> ok(
            String traceId,
            VerifyTransitionResult result
    ) {
        return ResponseEntity.ok()
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }

    private ResponseEntity<ApiResponse<AdminTicketPage>> ok(String traceId, AdminTicketPage result) {
        return ResponseEntity.ok()
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }

    private ResponseEntity<ApiResponse<TicketDetailView>> ok(String traceId, TicketDetailView result) {
        return ResponseEntity.ok()
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
