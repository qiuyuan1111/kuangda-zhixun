package cn.edu.cumt.campus.search.api;

import cn.edu.cumt.campus.search.api.dto.ApiResponse;
import cn.edu.cumt.campus.search.api.dto.AsrDataDto;
import cn.edu.cumt.campus.search.application.AsrTranscriptionService;
import cn.edu.cumt.campus.search.domain.exception.BizException;
import cn.edu.cumt.campus.search.domain.exception.ErrorCode;
import cn.edu.cumt.campus.search.domain.model.AsrTranscript;
import cn.edu.cumt.campus.search.infrastructure.config.SearchProperties;
import cn.edu.cumt.campus.search.infrastructure.security.AuthContext;
import cn.edu.cumt.campus.search.infrastructure.security.UserRateLimiter;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.Map;
import java.util.UUID;

/**
 * IF-C-03 POST /api/v1/search/asr —— 10 秒以内普通话语音转写（FR-C-010）。
 * 只做转写与回显，不自动发起寻座；失败时由前端回退文字输入或普通筛选。
 */
@RestController
@RequestMapping("/api/v1/search")
public class AsrController {

    private static final int MAX_KEY_LENGTH = 128;

    private final AsrTranscriptionService asrTranscriptionService;
    private final UserRateLimiter rateLimiter;
    private final SearchProperties properties;

    public AsrController(AsrTranscriptionService asrTranscriptionService,
                         UserRateLimiter rateLimiter,
                         SearchProperties properties) {
        this.asrTranscriptionService = asrTranscriptionService;
        this.rateLimiter = rateLimiter;
        this.properties = properties;
    }

    @PostMapping(value = "/asr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<AsrDataDto> transcribe(
            @RequestPart(name = "audio", required = false) MultipartFile audio,
            @RequestParam Map<String, String> formFields,
            @RequestHeader(name = "Idempotency-Key", required = false) String idempotencyKey) throws IOException {
        AuthContext.Principal principal = AuthContext.get();
        String traceId = principal != null && principal.traceId() != null
                ? principal.traceId() : UUID.randomUUID().toString();

        if (principal == null || principal.role() == null || !"STUDENT".equals(principal.role())) {
            throw new BizException(ErrorCode.FORBIDDEN, "仅普通学生可调用语音转写");
        }
        if (!rateLimiter.tryAcquire(principal.operatorId())) {
            throw new BizException(ErrorCode.TOO_MANY_REQUESTS, "请求过于频繁，请稍后重试");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "缺少必填请求头: Idempotency-Key");
        }
        if (idempotencyKey.length() > MAX_KEY_LENGTH) {
            throw new BizException(ErrorCode.BAD_REQUEST, "Idempotency-Key 长度非法（1~128）");
        }
        if (formFields != null && !formFields.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "请求包含未定义字段");
        }
        if (audio == null || audio.isEmpty()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "audio 缺失或为空文件，请重录或改用文字输入");
        }
        if (audio.getSize() > properties.getAsr().getMaxAudioBytes()) {
            throw new BizException(ErrorCode.BAD_REQUEST, "音频文件过大，请重录或改用文字输入");
        }

        AsrTranscript transcript = asrTranscriptionService.transcribe(
                audio.getBytes(), audio.getContentType(), audio.getOriginalFilename(),
                principal.operatorId(), idempotencyKey, traceId);
        return ApiResponse.ok(
                new AsrDataDto(transcript.text(), transcript.confidence(), transcript.durationMs()),
                traceId);
    }
}