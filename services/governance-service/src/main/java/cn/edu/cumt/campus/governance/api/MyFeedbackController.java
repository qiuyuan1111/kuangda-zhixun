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

@RestController
public class MyFeedbackController {

    private final FeedbackQueryService feedbackQueryService;

    public MyFeedbackController(FeedbackQueryService feedbackQueryService) {
        this.feedbackQueryService = feedbackQueryService;
    }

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
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
