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

@RestController
public class FeedbackController {

    private final FeedbackService feedbackService;

    public FeedbackController(FeedbackService feedbackService) {
        this.feedbackService = feedbackService;
    }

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
                .header(TraceIdSupport.HEADER, traceId)
                .body(new ApiResponse<>(0, "ok", traceId, result));
    }
}
