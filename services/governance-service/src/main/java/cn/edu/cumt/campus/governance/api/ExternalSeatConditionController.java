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

@RestController
public class ExternalSeatConditionController {

    private final ExternalSeatConditionService service;

    public ExternalSeatConditionController(ExternalSeatConditionService service) {
        this.service = service;
    }

    public record RepairReportRequest(String repairedAt, String evidence) {
    }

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
        return ResponseEntity.ok().body(new ApiResponse<>(0, "ok", traceId, result));
    }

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
        return ResponseEntity.ok().body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
