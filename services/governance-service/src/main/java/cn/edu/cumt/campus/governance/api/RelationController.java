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

@RestController
public class RelationController {

    private final RelationService relationService;

    public RelationController(RelationService relationService) {
        this.relationService = relationService;
    }

    public record DecisionRequest(String action, String reason) {
    }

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
        return ResponseEntity.ok().body(new ApiResponse<>(0, "ok", traceId, result));
    }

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
        return ResponseEntity.ok().body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
