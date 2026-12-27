package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.FeedbackService;
import cn.edu.cumt.campus.governance.application.FeedbackSubmissionCommand;
import cn.edu.cumt.campus.governance.domain.FeedbackSubmissionResult;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * 学生具体座位问题反馈提交接口（IF-E-01）。
 */
@RestController
public class FeedbackController {

    private final FeedbackService feedbackService;

    /**
     * 创建 {@link FeedbackController} 实例并注入所需依赖。
     *
     * @param feedbackService 入参 {@code feedbackService}
     */
    public FeedbackController(FeedbackService feedbackService) {
        this.feedbackService = feedbackService;
    }

    /**
     * 提交学生具体座位问题反馈（IF-E-01），完成鉴权、参数校验、幂等与建单。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param idempotencyKey Idempotency-Key 幂等键
     * @param request 请求 DTO
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @PostMapping(
            path = "/api/v1/governance/feedbacks",
            consumes = MediaType.APPLICATION_JSON_VALUE,
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<FeedbackSubmissionResult>> submit(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey,
            @RequestBody FeedbackRequest request,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        FeedbackSubmissionCommand command = request == null
                ? null
                : new FeedbackSubmissionCommand(request.ctx(), request.type(), request.description());
        FeedbackSubmissionResult result = feedbackService.submit(authorization, idempotencyKey, traceId, command);
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }
}
