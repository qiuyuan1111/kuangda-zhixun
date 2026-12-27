package cn.edu.cumt.campus.governance.api;

import cn.edu.cumt.campus.governance.application.FeedbackQueryService;
import cn.edu.cumt.campus.governance.domain.MyFeedbackPage;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 学生本人反馈进度查询接口（IF-E-02）。
 */
@RestController
public class MyFeedbackController {

    private final FeedbackQueryService feedbackQueryService;

    /**
     * 创建 {@link MyFeedbackController} 实例并注入所需依赖。
     *
     * @param feedbackQueryService 入参 {@code feedbackQueryService}
     */
    public MyFeedbackController(FeedbackQueryService feedbackQueryService) {
        this.feedbackQueryService = feedbackQueryService;
    }

    /**
     * 查询当前学生本人反馈进度列表（IF-E-02）。
     *
     * @param authorization Authorization 请求头（Bearer 令牌）
     * @param page 页码（从 1 开始，默认 1）
     * @param pageSize 每页条数（默认 20，最大 100）
     * @param status 状态过滤条件
     * @param servletRequest 当前 HTTP 请求，用于读取 traceId 与路径
     * @return 处理结果或查询结果
     */
    @GetMapping(
            path = "/api/v1/governance/feedbacks/mine",
            produces = MediaType.APPLICATION_JSON_VALUE
    )
    public ResponseEntity<ApiResponse<MyFeedbackPage>> mine(
            @RequestHeader(value = "Authorization", required = false) String authorization,
            @RequestParam(value = "page", required = false) Integer page,
            @RequestParam(value = "pageSize", required = false) Integer pageSize,
            @RequestParam(value = "status", required = false) String status,
            HttpServletRequest servletRequest
    ) {
        String traceId = TraceIdSupport.resolve(servletRequest);
        MyFeedbackPage result = feedbackQueryService.listMine(
                authorization, page, pageSize, status, traceId);
        return ResponseEntity.ok()
                .body(ApiResponse.ok(traceId, result));
    }
}
