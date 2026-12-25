package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.NoticeReviewUseCase;
import cn.edu.cumt.campus.resource.application.NoticeUploadUseCase;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * IF-A-07a/b & IF-A-10a/b/c/d 公告上传、待审审阅、原件下载、草稿修正与核验发布接口
 * （严格对齐 contracts/openapi/module-a.yaml）。
 */
@RestController
@RequestMapping("/api/v1/resource/notices")
public class NoticeController {

    private static final String DEFAULT_PAGE = "1";
    private static final String DEFAULT_PAGE_SIZE = "20";

    private final NoticeUploadUseCase noticeUploadUseCase;
    private final NoticeReviewUseCase noticeReviewUseCase;
    private final ObjectMapper objectMapper;

    public NoticeController(NoticeUploadUseCase noticeUploadUseCase,
                            NoticeReviewUseCase noticeReviewUseCase,
                            ObjectMapper objectMapper) {
        this.noticeUploadUseCase = noticeUploadUseCase;
        this.noticeReviewUseCase = noticeReviewUseCase;
        this.objectMapper = objectMapper;
    }

    /** IF-A-07a 上传教务原件/副本或公众号原图 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<NoticeUploadUseCase.UploadResult> uploadNoticeSource(
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestPart("file") MultipartFile file,
            @RequestPart(value = "annotatedFile", required = false) MultipartFile annotatedFile,
            @RequestParam("sourceType") String sourceType,
            @RequestParam("date") String date,
            @RequestParam("capturedAt") String capturedAt,
            @RequestParam("scope") String scopeJson,
            @RequestParam(value = "taskId", required = false) String taskId,
            @RequestParam(value = "roundId", required = false) String roundId,
            @RequestParam(value = "expectedRowCount", required = false) Integer expectedRowCount
    ) {
        AuthContext.Principal principal = AuthContext.get();
        CollectionScope scope;
        LocalDate targetDate;
        OffsetDateTime captured;
        byte[] origBytes;
        byte[] annotatedBytes;
        try {
            scope = objectMapper.readValue(scopeJson, CollectionScope.class);
            targetDate = LocalDate.parse(date);
            captured = OffsetDateTime.parse(capturedAt);
            origBytes = file.getBytes();
            annotatedBytes = annotatedFile != null ? annotatedFile.getBytes() : null;
        } catch (JsonProcessingException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "scope JSON 格式非法");
        } catch (DateTimeParseException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "date 或 capturedAt 格式非法");
        } catch (IOException ex) {
            throw new BizException(ErrorCode.BAD_REQUEST, "上传文件读取失败");
        }

        String effectiveRole = principal.hasRole("RESOURCE_ADMIN")
                ? "RESOURCE_ADMIN"
                : (principal.hasRole("COLLECTOR_SVC") ? "COLLECTOR_SVC" : principal.role());
        NoticeUploadUseCase.UploadResult result = noticeUploadUseCase.uploadAndIngest(
                new NoticeUploadUseCase.UploadCommand(
                        origBytes,
                        file.getOriginalFilename(),
                        file.getContentType(),
                        annotatedBytes,
                        annotatedFile != null ? annotatedFile.getOriginalFilename() : null,
                        annotatedFile != null ? annotatedFile.getContentType() : null,
                        sourceType,
                        targetDate,
                        captured,
                        scope,
                        taskId,
                        roundId,
                        expectedRowCount,
                        idempotencyKey,
                        principal.operatorId(),
                        effectiveRole,
                        principal.traceId()
                )
        );
        return ApiResponse.ok(principal.traceId(), result);
    }

    /** IF-A-10a 按轮次查看待审/历史公告清单与差异摘要 */
    @GetMapping
    public ApiResponse<Map<String, Object>> listNotices(
            @RequestParam(value = "status", required = false) String status,
            @RequestParam(value = "roundId", required = false) String roundId,
            @RequestParam(value = "date", required = false) String date,
            @RequestParam(value = "buildingId", required = false) String buildingId,
            @RequestParam(value = "page", defaultValue = DEFAULT_PAGE) int page,
            @RequestParam(value = "pageSize", defaultValue = DEFAULT_PAGE_SIZE) int pageSize) {
        AuthContext.Principal p = requireAdmin();
        LocalDate parsedDate = (date != null && !date.isBlank()) ? LocalDate.parse(date) : null;
        return ApiResponse.ok(p.traceId(),
                noticeReviewUseCase.listNotices(status, roundId, parsedDate, buildingId, page, pageSize));
    }

    /** IF-A-10b 查看公告核验详情、错误行与容量差异 */
    @GetMapping("/{noticeId}")
    public ApiResponse<Map<String, Object>> getNoticeDetail(@PathVariable("noticeId") String noticeId) {
        AuthContext.Principal p = requireAdmin();
        return ApiResponse.ok(p.traceId(), noticeReviewUseCase.getNoticeDetail(noticeId));
    }

    /** IF-A-10c 下载归档原件、副本或公众号原图 */
    @GetMapping("/{noticeId}/original")
    public ResponseEntity<byte[]> downloadOriginal(
            @PathVariable("noticeId") String noticeId,
            @RequestParam(value = "fileRole", required = false) String fileRole) {
        AuthContext.Principal p = requireAdmin();
        NoticeReviewUseCase.DownloadedFile file = noticeReviewUseCase.downloadOriginal(noticeId, fileRole);
        ContentDisposition disposition = ContentDisposition.attachment()
                .filename(file.filename(), StandardCharsets.UTF_8)
                .build();
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, disposition.toString())
                .header("X-Trace-Id", p.traceId())
                .contentType(MediaType.parseMediaType(file.contentType()))
                .body(file.bytes());
    }

    /** IF-A-10d 手工修正待审明细行并重新校验 */
    @PatchMapping("/{noticeId}/rows/{rowId}")
    public ApiResponse<NoticeReviewUseCase.PatchRowResponse> patchNoticeRow(
            @PathVariable("noticeId") String noticeId,
            @PathVariable("rowId") String rowId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody JsonNode rawBody) {
        AuthContext.Principal p = requireAdmin();
        NoticeReviewUseCase.PatchRowRequest request = noticeReviewUseCase.parsePatchRowRequest(rawBody);
        return ApiResponse.ok(p.traceId(),
                noticeReviewUseCase.patchNoticeRow(noticeId, rowId, request, idempotencyKey,
                        p.operatorId(), p.role(), p.traceId()));
    }

    /** IF-A-07b 公告人工核验确认发布或整份驳回 */
    @PostMapping("/{noticeId}/verify")
    public ApiResponse<NoticeReviewUseCase.VerifyResponse> verifyNotice(
            @PathVariable("noticeId") String noticeId,
            @RequestHeader("Idempotency-Key") String idempotencyKey,
            @RequestBody JsonNode body) {
        AuthContext.Principal p = requireAdmin();
        return ApiResponse.ok(p.traceId(),
                noticeReviewUseCase.verifyNotice(noticeId, body, idempotencyKey,
                        p.operatorId(), p.role(), p.traceId()));
    }

    private AuthContext.Principal requireAdmin() {
        AuthContext.Principal p = AuthContext.get();
        if (p == null || !p.hasRole("RESOURCE_ADMIN")) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅资源管理员可访问该公告管理接口（40301）");
        }
        return p;
    }
}
