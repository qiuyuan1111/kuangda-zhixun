package cn.edu.cumt.campus.governance.domain;

public record IdempotencyRecord(
        String callerId,
        String operation,
        String idempotencyKey,
        String requestHash,
        FeedbackSubmissionResult response
) {
}
