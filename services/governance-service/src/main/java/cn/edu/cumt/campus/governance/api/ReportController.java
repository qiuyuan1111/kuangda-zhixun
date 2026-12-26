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

/**
 * 运营报告创建、查询与短期签名下载接口（IF-E-07a/IF-E-07b/IF-E-07c）。
 */
@RestController
public class ReportController {

    private final ReportService reportService;

    /**
     * 创建 {@link ReportController} 实例并注入所需依赖。
     *
     * @param reportService 入参 {@code reportService}
     */
    public ReportController(ReportService reportService) {
        this.reportService = reportService;
    }

    /**
     * 报告创建请求体（结构化范围或自然语言提示）。
     */
    public record ReportRequest(String from, String to, String roomId, String prompt) {
    }

    /**
     * 创建运营报告生成任务（IF-E-07a）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     * @throws ApiException 业务校验、鉴权或状态冲突失败时抛出
     */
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
                .body(ApiResponse.ok(traceId, result));
    }

    /**
     * 查询报告状态与短期下载链接（IF-E-07b）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param reportId 报告编号
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(path = "/api/v1/governance/reports/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ReportView>> detail(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @PathVariable("id") String reportId,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        ReportView result = reportService.getReport(authorization, reportId, traceId);
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }

    /**
     * 校验签名与归属后下载报告 DOCX（IF-E-07c）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param reportId 报告编号
     * @param expires 签名过期时间（Unix 秒）
     * @param signature 下载链接签名值
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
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
                .contentLength(download.content().length)
                .body(download.content());
    }
}
