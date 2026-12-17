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

@RestController
public class HealthEventController {

    private final HealthDiagnosisService healthDiagnosisService;

    public HealthEventController(HealthDiagnosisService healthDiagnosisService) {
        this.healthDiagnosisService = healthDiagnosisService;
    }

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
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }

    @GetMapping(path = "/api/v1/governance/health-events/{eventId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<HealthEventDetailView>> detail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("eventId") String eventId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        HealthEventDetailView result = healthDiagnosisService.getEvent(authorization, eventId, traceId);
        return ResponseEntity.ok()
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
