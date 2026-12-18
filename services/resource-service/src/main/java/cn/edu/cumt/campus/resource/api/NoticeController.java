package cn.edu.cumt.campus.resource.api;

import cn.edu.cumt.campus.resource.api.dto.ApiResponse;
import cn.edu.cumt.campus.resource.application.NoticeUploadUseCase;
import cn.edu.cumt.campus.resource.domain.exception.BizException;
import cn.edu.cumt.campus.resource.domain.exception.ErrorCode;
import cn.edu.cumt.campus.resource.domain.model.CollectionScope;
import cn.edu.cumt.campus.resource.infrastructure.security.AuthContext;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;

/**
 * IF-A-07a 公告原件与副本上传接口（严格对齐 contracts/openapi/module-a.yaml）。
 */
@RestController
@RequestMapping("/api/v1/resource/notices")
public class NoticeController {

    private final NoticeUploadUseCase noticeUploadUseCase;
    private final ObjectMapper objectMapper;

    public NoticeController(NoticeUploadUseCase noticeUploadUseCase, ObjectMapper objectMapper) {
        this.noticeUploadUseCase = noticeUploadUseCase;
        this.objectMapper = objectMapper;
    }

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
                        principal.role(),
                        principal.traceId()
                )
        );
        return ApiResponse.ok(principal.traceId(), result);
    }
}
