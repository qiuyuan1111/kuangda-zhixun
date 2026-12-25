package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.ReportService;
import cn.edu.cumt.campus.governance.domain.ApiException;
import cn.edu.cumt.campus.governance.domain.ErrorCode;
import cn.edu.cumt.campus.governance.domain.ReportDownload;
import cn.edu.cumt.campus.governance.domain.ReportView;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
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
public class ReportController {

    private final ReportService reportService;

    public ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    public record ReportRequest(String from, String to, String roomId, String prompt) {
    }

    @PostMapping(
            path = "/api/v1/governance/reports",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<ReportView>> create(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody(required = false) ReportRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        if (request == null) {
            throw new ApiException(ErrorCode.BAD_REQUEST);
        }
        ReportView result = reportService.createReport(
                authorization, idempotencyKey, request.from(), request.to(),
                request.roomId(), request.prompt(), traceId);
        return ResponseEntity.ok()
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }

    @GetMapping(path = "/api/v1/governance/reports/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ReportView>> detail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("id") String reportId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        ReportView result = reportService.getReport(authorization, reportId, traceId);
        return ResponseEntity.ok()
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }

    @GetMapping(path = "/api/v1/governance/reports/{id}/download")
    public ResponseEntity<byte[]> download(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("id") String reportId,
            @RequestParam(value = "expires", required = false) Long expires,
            @RequestParam(value = "signature", required = false) String signature,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        ReportDownload download = reportService.downloadReport(
                authorization, reportId, expires, signature, traceId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(
                        "application/vnd.openxmlformats-officedocument.wordprocessingml.document"))
                .header(HttpHeaders.CONTENT_DISPOSITION,
                        "attachment; filename=\"" + download.filename() + "\"")
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .header("X-Trace-Id", traceId)
                .contentLength(download.content().length)
                .body(download.content());
    }
}
